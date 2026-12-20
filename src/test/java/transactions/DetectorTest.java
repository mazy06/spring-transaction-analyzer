package transactions;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DetectorTest {
    private static final String REPO = "interface OrderRepository extends JpaRepository<Order, Long> { @Modifying @Query(\"delete from Order\") int purge(); }";
    private static final String STOCK = "@Service class Stock { OrderRepository orders; @Transactional public void take(Order o) { orders.save(o); } @Transactional(propagation = Propagation.REQUIRES_NEW) public void log(Order o) { orders.save(o); } @Async public void later(Order o) { orders.findById(1L); } }";
    private static final String CLIENT = "@Component class Bank { RestTemplate http; String pay() { return http.getForObject(\"/pay\", String.class); } }";

    @TempDir Path dir;

    private List<Finding> findings(String... classes) throws IOException {
        Path folder = Files.createTempDirectory(dir, "p");
        List<String> all = new ArrayList<>(List.of(REPO, STOCK, CLIENT));
        all.addAll(List.of(classes));
        for (int i = 0; i < all.size(); i++) Files.writeString(folder.resolve("C" + i + ".java"), all.get(i));
        return new Detector(new Project(folder)).run();
    }

    private List<String> rules(String... classes) throws IOException { return findings(classes).stream().map(Finding::rule).sorted().toList(); }

    private static String service(String body) { return "@Service class S { OrderRepository orders; Stock stock; Bank bank; JdbcTemplate jdbc; TransactionTemplate template; Executor executor; " + body + " }"; }

    private void clean(String body) throws IOException { assertEquals(List.of(), rules(service(body)), body); }

    private void only(String rule, String body) throws IOException { assertEquals(List.of(rule), rules(service(body)), body); }

    @Test void selfCall() throws IOException {
        only("TX001", "public void a() { b(); } @Transactional public void b() { orders.save(null); }");
        only("TX001", "public void a(List<Order> l) { l.forEach(this::b); } @Transactional public void b(Order o) { orders.save(o); }");
        clean("@Transactional public void a() { b(); } @Transactional public void b() { orders.save(null); }");
        clean("public void a() { template.executeWithoutResult(s -> b()); } @Transactional public void b() { orders.save(null); }");
        // The private step is only reached from a transaction.
        clean("@Transactional public void a() { step(); } private void step() { b(); } @Transactional public void b() { orders.save(null); }");
        only("TX001", "@Transactional public void a() { executor.execute(() -> b()); } @Transactional public void b() { orders.save(null); }");
        assertEquals(Finding.Severity.LOW, findings(service("public void a() { b(); } @Transactional(readOnly = true) public void b() { orders.findAll(); }")).get(0).severity());
    }

    @Test void propagation() throws IOException {
        only("TX002", "@Transactional public void a() { b(); } @Transactional(propagation = Propagation.REQUIRES_NEW) public void b() { orders.save(null); }");
        clean("@Transactional(propagation = Propagation.REQUIRES_NEW) public void b() { b(1); } @Transactional(propagation = Propagation.REQUIRES_NEW) public void b(int n) { orders.save(null); }");
    }

    @Test void methodsWithoutProxy() throws IOException {
        for (String kind : List.of("private", "public final", "public static", "@PostConstruct public")) only("TX003", "@Transactional " + kind + " void a() { }");
        clean("@Transactional void a() { } @Transactional protected void b() { }");
    }

    @Test void checkedExceptions() throws IOException {
        String body = "public void a() throws IOException { orders.save(null); if (orders == null) throw new IOException(); }";
        only("TX004", "@Transactional " + body);
        clean("@Transactional(rollbackFor = Exception.class) " + body);
        clean("@Transactional " + body.replace("IOException", "IllegalStateException"));
        assertEquals(List.of(), rules(service("@Transactional " + body), "@EnableTransactionManagement(rollbackOn = RollbackOn.ALL_EXCEPTIONS) class Config {}"));
        assertEquals(List.of("TX004"), rules(service("@Transactional " + body.replace("IOException", "Refused")), "class Refused extends Exception {}"));
        assertEquals(List.of(), rules(service("@Transactional " + body.replace("IOException", "Refused")), "class Refused extends RuntimeException {}"));
    }

    @Test void caughtExceptions() throws IOException {
        only("TX005", "@Transactional public void a() { try { stock.take(null); } catch (RuntimeException e) { } }");
        clean("@Transactional public void a() { try { stock.log(null); } catch (RuntimeException e) { } }");
        clean("@Transactional public void a() { try { stock.take(null); } catch (RuntimeException e) { throw e; } }");
        clean("@Transactional public void a() { try { stock.take(null); } catch (NumberFormatException e) { } }");
        only("TX006", "@Transactional public void a() { try { jdbc.update(\"a\"); jdbc.update(\"b\"); } catch (Exception e) { } }");
    }

    @Test void remoteCalls() throws IOException {
        Finding f = findings(service("@Transactional public void a() { orders.save(null); b(); } private void b() { bank.pay(); }")).get(0);
        assertEquals("TX007", f.rule());
        assertEquals(Finding.Severity.HIGH, f.severity());
        assertEquals(List.of("S.a", "S.b", "Bank.pay", "RestTemplate.getForObject"), f.steps().stream().map(Finding.Step::label).toList());
        only("TX007", "public void a() { template.execute(s -> bank.pay()); }");
        clean("public void a() { bank.pay(); stock.take(null); }");
        clean("@Transactional public void a() { executor.execute(() -> bank.pay()); }");
        clean("@Transactional public void a() { runAfterCommit(() -> bank.pay()); } void runAfterCommit(Runnable r) { }");
        assertEquals(List.of("TX007"), rules(service("@Transactional public void a() { remote.get(); } Remote remote;"), "@FeignClient(\"x\") interface Remote { String get(); }"));
    }

    @Test void otherThreads() throws IOException {
        only("TX008", "@Transactional public void a() { orders.save(null); stock.later(null); }");
        clean("@Transactional public void a() { stock.later(null); orders.save(null); }");
    }

    @Test void afterCommit() throws IOException {
        only("TX009", "@TransactionalEventListener public void on(Order o) { orders.save(o); }");
        clean("@TransactionalEventListener public void on(Order o) { stock.log(o); }");
        clean("@Async @TransactionalEventListener public void on(Order o) { orders.save(o); }");
        clean("@TransactionalEventListener @Transactional(propagation = Propagation.REQUIRES_NEW) public void on(Order o) { orders.save(o); }");
    }

    @Test void readOnly() throws IOException {
        only("TX010", "@Transactional(readOnly = true) public void a() { orders.save(null); }");
        only("TX010", "@Transactional(readOnly = true) public void a() { stock.take(null); }");
        clean("@Transactional(readOnly = true) public void a() { stock.log(null); }");
        assertEquals(List.of(), rules("@Service @Transactional(readOnly = true) class T { OrderRepository orders; public void a() { orders.findAll(); } @Transactional public void b() { orders.save(null); } }"));
    }

    @Test void missingTransaction() throws IOException {
        only("TX011", "public void a() { orders.purge(); }");
        only("TX012", "public void a() { orders.save(null); orders.delete(null); }");
        clean("public void a(boolean b) { if (b) orders.save(null); else orders.delete(null); }");
        clean("public void a(boolean b) { if (b) { orders.save(null); return; } orders.delete(null); }");
        clean("public void a() { try { orders.save(null); } catch (Exception e) { orders.delete(null); } }");
        clean("@Transactional public void a() { b(); } private void b() { orders.save(null); orders.delete(null); }");
    }

    @Test void notARelationalRepository() throws IOException {
        assertEquals(List.of(), rules("interface Logs extends MongoRepository<Log, String> {}", "class L { Logs logs; void a() { logs.save(null); logs.save(null); } }"));
    }

    @Test void interfacesInheritanceAndMeta() throws IOException {
        assertEquals(List.of("TX007"), rules("interface Pay { void go(); }", "class PayImpl implements Pay { Bank bank; public void go() { bank.pay(); } }", service("Pay pay; @Transactional public void a() { pay.go(); }")));
        assertEquals(List.of("TX007"), rules("@Transactional class Base {}", "class Child extends Base { Bank bank; public void a() { bank.pay(); } }"));
        assertEquals(List.of("TX007"), rules("@Transactional @interface Write {}", service("@Write public void a() { bank.pay(); }")));
    }

    @Test void comments() throws IOException {
        clean("// tx-ignore TX012 : nettoyage sans importance\npublic void a() { orders.save(null); orders.delete(null); }");
    }

    @Test void commandLine() throws IOException {
        Path html = dir.resolve("r.html");
        assertEquals(1, run("examples"));
        assertEquals(0, run("examples", "--format", "html", "--output", html.toString(), "--fail-on", "never"));
        String page = Files.readString(html);
        assertFalse(page.contains("{{data}}"));
        assertTrue(page.contains("\"where\":\"OrderService.pay\""));
        assertEquals(2, run(dir.resolve("nowhere").toString()));
        assertEquals(2, run("--fail-on", "x"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Main.run(new String[]{"examples", "--format", "github"}, new PrintStream(out), new PrintStream(OutputStream.nullOutputStream()));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("::error file=boutique/OrderService.java,line="));
    }

    private static int run(String... args) { PrintStream none = new PrintStream(OutputStream.nullOutputStream()); return Main.run(args, none, none); }
}
