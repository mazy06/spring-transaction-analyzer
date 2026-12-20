package transactions;

import static transactions.Finding.Severity.*;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import java.util.*;
import java.util.regex.*;
import transactions.Finding.Step;
import transactions.Project.*;

/** Follows each transaction and looks for what Spring does differently from what the code seems to say. */
final class Detector {
    private static final Pattern IGNORE = Pattern.compile("tx-ignore:?\\s+((?:TX\\d{3}[,\\s]*)+)");
    private static final String HTTP = "RestTemplate|RestOperations|WebClient|RestClient|HttpClient|CloseableHttpClient|OkHttpClient|WebServiceTemplate|HttpURLConnection|AsyncRestTemplate|OAuth2RestTemplate";
    private static final String MAIL = "JavaMailSender|MailSender|JavaMailSenderImpl";
    private static final String BROKER = "KafkaTemplate|KafkaOperations|RabbitTemplate|AmqpTemplate|RabbitOperations|JmsTemplate|StreamBridge|SqsTemplate|SqsClient|SnsClient|PulsarTemplate";
    private static final String STORAGE = "S3Client|AmazonS3|S3Template|MinioClient|BlobServiceClient|Storage";
    private static final String BROAD = "Exception|RuntimeException|Throwable|DataAccessException|DataIntegrityViolationException|PersistenceException|TransactionException|ConstraintViolationException|OptimisticLockingFailureException|ObjectOptimisticLockingFailureException";
    private static final int DEPTH = 6;

    /** Work done in a transaction, with the calls that lead to it. */
    record Effect(String kind, String label, Call call, List<Call> path) {}

    /** One transactional method, for the overview. */
    record Summary(Method method, int writes, int remote) {}

    private final Project p;
    private final List<Finding> findings = new ArrayList<>();
    private final Map<Method, Boolean> bare = new HashMap<>();
    private final Map<Method, List<Effect>> effects = new HashMap<>();
    final List<Summary> summaries = new ArrayList<>();

    Detector(Project p) { this.p = p; }

    List<Finding> run() {
        for (Method m : p.methods) {
            if (m.node.getBody().isEmpty()) continue;
            annotation(m);
            selfCalls(m);
            if (m.opens()) { rollback(m); swallowed(m); readOnly(m); parallel(m); summaries.add(new Summary(m, (int) effects(m).stream().filter(e -> e.kind.equals("write")).count(), (int) effects(m).stream().filter(e -> !e.kind.equals("write")).count())); }
            else missing(m);
            afterCommit(m);
        }
        remote();
        findings.sort(Comparator.comparing(Finding::severity).thenComparing(Finding::rule).thenComparing(Finding::file).thenComparing(Finding::line));
        return findings;
    }

    // ---- What a call does ------------------------------------------------------------------

    private String write(Call c) {
        if (c.target() == null) return c.name().equals("executeUpdate") ? "executeUpdate()" : null;
        if (p.repository(c.target())) {
            boolean declared = c.to().stream().anyMatch(t -> Project.has(t.node, "Modifying"));
            return declared || c.name().matches("(save|delete|remove|insert|update|persist|upsert|merge|flush)\\w*") && c.to().stream().noneMatch(t -> t.node.getBody().isPresent()) ? c.target() + "." + c.name() : null;
        }
        boolean yes = switch (c.target()) {
            case "EntityManager", "Session", "StatelessSession" -> c.name().matches("persist|merge|remove|save|saveOrUpdate|update|delete|insert|upsert");
            case "JdbcTemplate", "NamedParameterJdbcTemplate", "JdbcOperations", "NamedParameterJdbcOperations" -> c.name().matches("update|batchUpdate");
            case "JdbcClient" -> chain(c).contains("update");
            default -> false;
        };
        return yes ? c.target() + "." + c.name() : null;
    }

    private String[] remoteKind(Call c) {
        if (c.target() == null) return null;
        Type t = p.types.get(c.target());
        if (t != null) return t.isInterface() && (Project.has(t.node, "FeignClient", "HttpExchange", "RegisterRestClient") || t.node.getMethods().stream().anyMatch(m -> Project.has(m, "GetExchange", "PostExchange", "PutExchange", "DeleteExchange", "PatchExchange"))) ? new String[]{"http", c.target() + "." + c.name()} : null;
        Set<String> names = chain(c);
        if (c.target().equals("Thread") && c.name().equals("sleep")) return new String[]{"sleep", "Thread.sleep"};
        if (c.target().matches(HTTP)) {
            String verb = names.stream().filter(n -> n.matches("(get|post|put|patch|delete|head|options|exchange|execute)\\w*|method|send\\w*|newCall|marshalSendAndReceive|getInputStream|getResponseCode|connect")).filter(n -> !n.matches("get(RequestFactory|MessageConverters|Interceptors|ErrorHandler|UriTemplateHandler)")).findFirst().orElse(null);
            return verb == null ? null : new String[]{"http", c.target() + "." + verb};
        }
        if (c.target().matches(MAIL) && c.name().equals("send")) return new String[]{"mail", c.target() + ".send"};
        if (c.target().matches(BROKER) && c.name().matches("(send|convertAndSend|convertSendAndReceive|publish)\\w*")) return new String[]{"broker", c.target() + "." + c.name()};
        if (c.target().matches(STORAGE) && c.name().matches("(put|get|upload|download|delete|copy|create)\\w*(Object|Blob|File|\\b)\\w*")) return new String[]{"storage", c.target() + "." + c.name()};
        return null;
    }

    /** Names called one after the other from here, in client.post().uri(…).retrieve(). */
    private static Set<String> chain(Call c) {
        Set<String> names = new LinkedHashSet<>(List.of(c.name()));
        for (Node n = c.node(); n.getParentNode().orElse(null) instanceof MethodCallExpr next && next.getScope().orElse(null) == n; n = next) names.add(next.getNameAsString());
        return names;
    }

    /** Writes and remote calls reached from a method in the same transaction, the shortest path for each. */
    private List<Effect> effects(Method root) {
        List<Effect> known = effects.get(root);
        if (known != null) return known;
        List<Effect> out = new ArrayList<>();
        effects.put(root, out);
        follow(root.calls.stream().filter(c -> c.mode() == Mode.INLINE).toList(), out);
        return out;
    }

    private void follow(List<Call> first, List<Effect> out) {
        record Todo(Call call, List<Call> path) {}
        Deque<Todo> todo = new ArrayDeque<>();
        first.forEach(c -> todo.add(new Todo(c, List.of())));
        Set<Method> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            Todo t = todo.remove();
            List<Call> path = new ArrayList<>(t.path);
            path.add(t.call);
            String w = write(t.call);
            if (w != null) { out.add(new Effect("write", w, t.call, path)); continue; }
            String[] r = remoteKind(t.call);
            if (r != null) { out.add(new Effect(r[0], r[1], t.call, path)); continue; }
            if (path.size() >= DEPTH) continue;
            for (Method m : t.call.to()) {
                if (Project.has(m.node, "Async") || !t.call.self() && m.tx != null && m.ineffective == null && m.tx.separate() || !seen.add(m)) continue;
                m.calls.stream().filter(c -> c.mode() == Mode.INLINE).forEach(c -> todo.add(new Todo(c, path)));
            }
        }
    }

    private boolean writes(Method m) { return effects(m).stream().anyMatch(e -> e.kind.equals("write")); }

    /** Can this method run without any transaction? */
    private boolean bare(Method m) {
        if (m.opens()) return false;
        Boolean known = bare.get(m);
        if (known != null) return known;
        bare.put(m, false);
        boolean result = m.callers.isEmpty() || m.callers.stream().anyMatch(c -> c.mode() != Mode.TEMPLATE && (c.mode() == Mode.THREAD || c.from() != m && bare(c.from())));
        bare.put(m, result);
        return result;
    }

    // ---- Annotation without effect ---------------------------------------------------------

    private void annotation(Method m) {
        if (m.ineffective == null) return;
        boolean init = m.ineffective.startsWith("@");
        add(m, m.node, "TX003", HIGH, init ? "@Transactional sur une méthode @PostConstruct" : "@Transactional sur une méthode " + m.ineffective, m.label(),
            init ? "Spring appelle @PostConstruct sur l'objet lui-même, avant de créer son proxy. Aucune transaction n'est ouverte."
                : "Spring ouvre la transaction dans un proxy, une sous-classe qui redéfinit la méthode. Une méthode " + m.ineffective + " ne peut pas être redéfinie : l'annotation est ignorée" + (m.ineffective.equals("finale") ? ", et la méthode s'exécute sur le proxy, dont les champs sont vides." : "."),
            init ? "Écoute plutôt ApplicationReadyEvent avec @EventListener, ou utilise TransactionTemplate." : "Rends la méthode publique" + (m.ineffective.equals("privée") ? " et appelle-la depuis un autre bean, ou place l'annotation sur la méthode publique qui l'appelle." : ", sans " + (m.ineffective.equals("finale") ? "final" : "static") + "."),
            List.of(new Step(init ? "Démarrage de Spring" : "Appel", "", false, false), new Step(m.node.getNameAsString() + "()", "@Transactional ignorée", false, true)));
    }

    private void selfCalls(Method m) {
        for (Call c : m.calls) {
            if (!c.self() || c.mode() == Mode.LATER) continue;
            for (Method t : c.to()) {
                if (t.tx == null || t.ineffective != null || t == m || !t.tx.open() && !t.tx.separate()) continue;
                String name = t.node.getNameAsString() + "()";
                boolean open = c.mode() == Mode.TEMPLATE || c.mode() == Mode.INLINE && !bare(m);
                if (!open && t.tx.open()) {
                    add(m, c.node(), "TX001", t.tx.readOnly() ? LOW : writes(t) ? HIGH : MEDIUM, "Appel interne : @Transactional ignorée", m.label() + " → " + name,
                        m.node.getNameAsString() + "() appelle " + name + " sur le même objet, sans passer par le proxy de Spring. L'annotation est ignorée" + (t.tx.readOnly() ? "." : " : chaque écriture est validée séparément, et une erreur au milieu n'annule rien."),
                        "Place @Transactional sur " + m.node.getNameAsString() + "(), ou déplace " + name + " dans un autre bean. TransactionTemplate convient aussi pour un bloc précis.",
                        List.of(new Step(m.label(), "sans transaction", false, false), new Step(name, "@Transactional ignorée", false, true)));
                } else if (open && !t.tx.onClass() && t.tx.separate() && !(m.tx != null && m.tx.propagation().equals(t.tx.propagation())))
                    add(m, c.node(), "TX002", t.tx.propagation().equals("REQUIRES_NEW") ? HIGH : MEDIUM, "Appel interne : " + t.tx.propagation() + " ignorée", m.label() + " → " + name,
                        "L'appel ne passe pas par le proxy de Spring. " + name + " s'exécute donc dans la transaction de " + m.node.getNameAsString() + "()" + (t.tx.propagation().equals("REQUIRES_NEW") ? " : si celle-ci est annulée, son travail l'est aussi." : "."),
                        "Déplace " + name + " dans un autre bean, ou utilise un TransactionTemplate avec la propagation voulue.",
                        List.of(new Step(m.label(), "", true, false), new Step(name, t.tx.propagation() + " ignorée", true, true)));
            }
        }
    }

    // ---- Rollback --------------------------------------------------------------------------

    private void rollback(Method m) {
        if (p.rollbackOnAll || !writes(m) || m.tx.readOnly()) return;
        for (var type : m.node.getThrownExceptions()) {
            String e = Project.simple(type);
            if (!Boolean.TRUE.equals(p.checked(e)) || m.tx.rollback().matches(".*\\b(Exception|Throwable|" + Pattern.quote(e) + ")\\b.*")) continue;
            Effect w = effects(m).stream().filter(x -> x.kind.equals("write")).findFirst().orElseThrow();
            boolean thrown = m.node.findAll(ThrowStmt.class).stream().anyMatch(t -> t.getExpression() instanceof ObjectCreationExpr o && Boolean.TRUE.equals(p.checked(o.getType().getNameAsString())) && after(t, w.path.get(0).node()));
            add(m, m.node, "TX004", thrown ? HIGH : MEDIUM, "Une exception vérifiée n'annule pas la transaction", m.label(),
                "Spring annule la transaction pour une RuntimeException, pas pour " + e + ". Si elle survient après " + w.label + ", l'écriture est validée malgré l'erreur.",
                "@Transactional(rollbackFor = Exception.class)\nOu lance une RuntimeException.\nSpring 6.2 permet aussi de le régler partout : @EnableTransactionManagement(rollbackOn = ALL_EXCEPTIONS).",
                List.of(new Step(m.label(), "", true, false), new Step(w.label, "écrit", true, false), new Step(e, "exception vérifiée", true, true), new Step("Validée", "au lieu d'être annulée", false, true)));
            return;
        }
    }

    private static boolean after(Node a, Node b) { return a.getBegin().isPresent() && b.getBegin().isPresent() && a.getBegin().get().isAfter(b.getBegin().get()); }

    private static boolean inside(Node n, Node parent) { for (Node x = n; x != null; x = x.getParentNode().orElse(null)) if (x == parent) return true; return false; }

    private static boolean looped(Node n) { for (Node x = n; x != null && !(x instanceof BodyDeclaration<?>); x = x.getParentNode().orElse(null)) if (x instanceof ForStmt || x instanceof ForEachStmt || x instanceof WhileStmt || x instanceof LambdaExpr) return true; return false; }

    private void swallowed(Method m) {
        for (TryStmt t : m.node.findAll(TryStmt.class)) for (CatchClause k : t.getCatchClauses()) {
            List<String> caught = k.getParameter().getType().isUnionType() ? k.getParameter().getType().asUnionType().getElements().stream().map(Project::simple).toList() : List.of(Project.simple(k.getParameter().getType()));
            if (caught.stream().noneMatch(c -> c.matches(BROAD)) || !k.findAll(ThrowStmt.class).isEmpty() || k.toString().matches("(?s).*(setRollbackOnly|markRollback|rethrow|sneakyThrow).*")) continue;
            List<Call> tried = m.calls.stream().filter(c -> c.mode() == Mode.INLINE && inside(c.node(), t.getTryBlock())).toList();
            Call doomed = tried.stream().filter(c -> !c.self() && (c.to().stream().anyMatch(x -> x.opens() && !x.tx.separate() && writes(x)) || write(c) != null && p.repository(String.valueOf(c.target())))).findFirst().orElse(null);
            if (doomed != null) {
                String label = doomed.target() + "." + doomed.name();
                boolean loop = looped(t);
                add(m, t, "TX005", loop ? HIGH : MEDIUM, "Exception attrapée, transaction déjà condamnée", m.label(),
                    label + " participe à la même transaction. S'il échoue, Spring la marque comme à annuler avant que le catch ne reçoive l'exception. " + (loop ? "Tous les éléments déjà traités dans la boucle sont perdus" : "Le reste du travail est perdu") + ", et la fin de la méthode lève UnexpectedRollbackException.",
                    "Si l'échec est acceptable, isole l'appel dans un autre bean avec @Transactional(propagation = Propagation.REQUIRES_NEW). Sinon, laisse passer l'exception.",
                    List.of(new Step(m.label(), "", true, false), new Step(label, "échoue, transaction condamnée", true, true), new Step("catch", "l'exception disparaît", true, false), new Step("Tout est annulé", "UnexpectedRollbackException", false, true)));
                continue;
            }
            List<Effect> w = effects(m).stream().filter(e -> e.kind.equals("write")).toList(), in = w.stream().filter(e -> inside(e.path.get(0).node(), t.getTryBlock())).toList();
            if (in.isEmpty() || w.size() < 2) continue;
            add(m, t, "TX006", MEDIUM, "Exception attrapée : travail incomplet validé", m.label(),
                "Le catch arrête l'exception, donc Spring valide la transaction. Les écritures faites avant l'erreur restent, les suivantes manquent.",
                "Laisse passer l'exception, relance-la après l'avoir journalisée, ou appelle TransactionAspectSupport.currentTransactionStatus().setRollbackOnly() dans le catch.",
                List.of(new Step(m.label(), "", true, false), new Step(in.get(0).label, "échoue en cours de route", true, true), new Step("catch", "l'exception disparaît", true, false), new Step("Validée", "travail incomplet", false, true)));
        }
    }

    // ---- Remote calls ----------------------------------------------------------------------

    private void remote() {
        Map<Node, List<Map.Entry<Method, Effect>>> sites = new LinkedHashMap<>();
        for (Method m : p.methods) {
            if (m.opens()) effects(m).stream().filter(e -> !e.kind.equals("write")).forEach(e -> sites.computeIfAbsent(e.call.node(), k -> new ArrayList<>()).add(Map.entry(m, e)));
            List<Effect> template = new ArrayList<>();
            follow(m.calls.stream().filter(c -> c.mode() == Mode.TEMPLATE).toList(), template);
            template.stream().filter(e -> !e.kind.equals("write")).forEach(e -> sites.computeIfAbsent(e.call.node(), k -> new ArrayList<>()).add(Map.entry(m, e)));
        }
        sites.values().forEach(roots -> {
            var first = roots.stream().min(Comparator.comparingInt(r -> r.getValue().path.size())).orElseThrow();
            Method m = first.getKey();
            Effect e = first.getValue();
            boolean writer = roots.stream().anyMatch(r -> writes(r.getKey()));
            List<Step> steps = new ArrayList<>(List.of(new Step(m.label(), "", true, false)));
            for (Call c : e.path.subList(0, e.path.size() - 1)) steps.add(new Step(c.to().isEmpty() ? c.name() : c.to().get(0).label(), "", true, false));
            String note = switch (e.kind) { case "http" -> "attend la réponse"; case "mail" -> "envoi immédiat"; case "broker" -> "message envoyé"; case "storage" -> "fichier transféré"; default -> "attend"; };
            steps.add(new Step(e.label, note, true, true));
            String others = roots.size() > 1 ? " " + (roots.size() - 1) + (roots.size() == 2 ? " autre transaction passe" : " autres transactions passent") + " par cet appel." : "";
            boolean message = e.kind.matches("mail|broker");
            add(e.call.from(), e.call.node(), "TX007", e.kind.equals("http") && writer ? HIGH : MEDIUM, switch (e.kind) { case "http" -> "Appel HTTP pendant une transaction"; case "mail" -> "E-mail envoyé pendant une transaction"; case "broker" -> "Message publié pendant une transaction"; case "storage" -> "Fichier distant pendant une transaction"; default -> "Attente pendant une transaction"; }, m.label() + (e.path.size() > 1 ? " → " + e.call.from().label() : ""),
                (message ? "Le message part même si la transaction est ensuite annulée, et son destinataire peut le lire avant la validation." : e.kind.equals("sleep") ? "La connexion à la base reste occupée pendant l'attente." : "La connexion à la base et les verrous restent pris pendant toute la réponse. Si le service distant ralentit, toutes les connexions du pool finissent occupées. Et une annulation ne défait pas l'appel.") + others,
                message ? "Publie un événement dans la transaction, et fais l'envoi dans une méthode @TransactionalEventListener : elle s'exécute après la validation." : e.kind.equals("sleep") ? "Sors l'attente de la méthode @Transactional." : "Fais l'appel avant ou après la transaction, et garde une transaction courte pour les écritures. TransactionTemplate aide à délimiter le bloc.", steps);
        });
    }

    private void parallel(Method m) {
        List<Call> before = m.calls.stream().filter(c -> c.mode() == Mode.INLINE && (write(c) != null || c.to().stream().anyMatch(this::writes))).toList();
        Set<Node> seen = new HashSet<>();
        for (Call c : m.calls) {
            boolean async = c.mode() == Mode.INLINE && !c.self() && c.to().stream().anyMatch(t -> Project.has(t.node, "Async")), thread = c.mode() == Mode.THREAD && (write(c) != null || c.target() != null && p.repository(c.target()) || !c.to().isEmpty());
            Call first = before.stream().filter(b -> b != c && after(c.node(), b.node())).findFirst().orElse(null);
            if (!async && !thread || first == null || !seen.add(async ? c.node() : c.node().findAncestor(Statement.class).map(Node.class::cast).orElse(c.node()))) continue;
            String label = (c.target() == null || c.self() ? "" : c.target() + ".") + c.name() + "()";
            add(m, c.node(), "TX008", MEDIUM, "Autre thread lancé avant la validation", m.label(),
                label + " s'exécute dans un autre thread, sans cette transaction. Il peut démarrer avant la validation et ne pas trouver les données écrites, et son travail ne sera pas annulé avec le reste.",
                "Publie un événement, puis lance le traitement dans une méthode @Async @TransactionalEventListener : elle démarre après la validation.",
                List.of(new Step(m.label(), "", true, false), new Step(first.target() == null ? first.name() : first.target() + "." + first.name(), "écrit, pas encore validé", true, false), new Step(label, "autre thread, données invisibles", false, true)));
        }
    }

    // ---- Lost or missing writes ------------------------------------------------------------

    private void readOnly(Method m) {
        if (!m.tx.readOnly()) return;
        effects(m).stream().filter(e -> e.kind.equals("write")).findFirst().ifPresent(e -> {
            List<Step> steps = new ArrayList<>(List.of(new Step(m.label(), "lecture seule", true, false)));
            for (Call c : e.path.subList(0, e.path.size() - 1)) steps.add(new Step(c.to().isEmpty() ? c.name() : c.to().get(0).label(), "", true, false));
            steps.add(new Step(e.label, "écriture perdue ou refusée", true, true));
            boolean jdbc = e.label.contains("Jdbc");
            add(m, e.path.get(0).node(), "TX010", HIGH, "Écriture dans une transaction en lecture seule", m.label(),
                (jdbc ? "La transaction est ouverte avec readOnly = true : PostgreSQL et MySQL refusent alors l'écriture." : "Avec readOnly = true, Hibernate n'envoie plus les modifications à la base : elles sont perdues sans erreur, ou refusées par la base.") + (m.tx.onClass() ? " Le réglage vient de l'annotation de la classe." : ""),
                "Retire readOnly = true, ou ajoute @Transactional sur cette méthode si l'annotation est sur la classe.", steps);
        });
    }

    private void afterCommit(Method m) {
        AnnotationExpr a = Project.get(m.node, "TransactionalEventListener");
        if (a == null || Project.has(m.node, "Async")) return;
        Expression phase = Project.member(a, "phase");
        if (phase != null && phase.toString().contains("BEFORE_COMMIT") || m.tx != null && m.tx.separate()) return;
        effects(m).stream().filter(e -> e.kind.equals("write") && e.path.stream().noneMatch(c -> c.to().stream().anyMatch(t -> !c.self() && t.tx != null && t.tx.separate()))).findFirst().ifPresent(e ->
            add(m, m.node, "TX009", HIGH, "Écriture après la validation : elle est perdue", m.label(),
                "@TransactionalEventListener s'exécute après la validation. L'ancienne transaction est finie, mais encore attachée au thread : l'écriture la rejoint et n'est jamais validée.",
                "Ajoute @Transactional(propagation = Propagation.REQUIRES_NEW) sur la méthode, ou @Async pour changer de thread.",
                List.of(new Step("Transaction", "", true, false), new Step("Validation", "", true, false), new Step(m.label(), "après la validation", false, false), new Step(e.label, "jamais validée", false, true))));
    }

    private void missing(Method m) {
        if (m.tx != null || !bare(m)) return;
        List<Call> direct = m.calls.stream().filter(c -> c.mode() == Mode.INLINE && write(c) != null).toList();
        for (Call c : direct) {
            Method t = c.to().isEmpty() ? null : c.to().get(0);
            if (t == null || t.tx != null || c.target() == null || !p.repository(c.target()) || !(Project.has(t.node, "Modifying") || t.node.getNameAsString().matches("(delete|remove)\\w*By[A-Z]\\w*"))) continue;
            add(m, c.node(), "TX011", HIGH, "Requête d'écriture sans transaction", m.label(),
                c.target() + "." + c.name() + " a besoin d'une transaction, et Spring Data n'en ouvre pas pour une méthode ajoutée au repository. L'appel échoue avec TransactionRequiredException.",
                "Ajoute @Transactional sur " + m.node.getNameAsString() + "(), ou sur la méthode du repository.",
                List.of(new Step(m.label(), "sans transaction", false, false), new Step(c.target() + "." + c.name(), "TransactionRequiredException", false, true)));
            return;
        }
        for (int i = 0; i < direct.size(); i++) for (int j = i + 1; j < direct.size(); j++) {
            Call a = direct.get(i), b = direct.get(j);
            if (exclusive(a.node(), b.node())) continue;
            add(m, m.node, "TX012", MEDIUM, "Plusieurs écritures sans transaction commune", m.label(),
                "Chaque écriture est validée seule. Si " + b.target() + "." + b.name() + " échoue, " + a.target() + "." + a.name() + " reste en base et les données deviennent incohérentes.",
                "Ajoute @Transactional sur " + m.node.getNameAsString() + "(), ou déplace ces écritures dans un service transactionnel.",
                List.of(new Step(m.label(), "sans transaction", false, false), new Step(a.target() + "." + a.name(), "validée seule", false, false), new Step(b.target() + "." + b.name(), "peut échouer", false, true)));
            return;
        }
    }

    /** Two branches of the same condition, or a first call followed by a return: never both. */
    private static boolean exclusive(Node a, Node b) {
        for (Node x = a; x != null && !(x instanceof BodyDeclaration<?>); x = x.getParentNode().orElse(null)) {
            if (inside(b, x)) return x instanceof IfStmt || x instanceof SwitchStmt || x instanceof SwitchExpr || x instanceof ConditionalExpr || x instanceof TryStmt t && t.getCatchClauses().stream().anyMatch(k -> inside(a, k) != inside(b, k));
            if (x instanceof ReturnStmt || x instanceof ThrowStmt || x instanceof BlockStmt block && block.getStatements().stream().anyMatch(s -> s instanceof ReturnStmt || s instanceof ThrowStmt || s instanceof ContinueStmt)) return true;
        }
        return false;
    }

    // ---- Findings --------------------------------------------------------------------------

    private void add(Method m, Node at, String rule, Finding.Severity severity, String title, String where, String why, String fix, List<Step> steps) {
        if (ignored(m, rule)) return;
        int line = at instanceof MethodDeclaration d ? d.getName().getBegin().map(b -> b.line).orElse(1) : at.getBegin().map(b -> b.line).orElse(1);
        // The whole method, when it is short enough, says more than the line alone.
        String whole = m.node.toString(), part = whole.lines().count() <= 22 ? whole : at.findAncestor(Statement.class).map(Object::toString).filter(s -> s.lines().count() <= 22).orElse(at.toString());
        if (at == m.node && whole.lines().count() > 22) part = String.join("\n", whole.lines().limit(18).toList()) + "\n    // …";
        findings.add(new Finding(rule, severity, title, m.type.source.file(), line, where, why, fix, part.length() > 1800 ? part.substring(0, 1800) + "…" : part, steps));
    }

    /** A comment "tx-ignore TX007" in the method, or right above it, silences the rule. */
    private boolean ignored(Method m, String rule) {
        int from = m.node.getBegin().map(b -> b.line).orElse(0), to = m.node.getEnd().map(b -> b.line).orElse(0);
        for (Comment c : m.type.source.comments()) {
            int start = c.getBegin().map(b -> b.line).orElse(0), end = c.getEnd().map(b -> b.line).orElse(0);
            if (end < from - 1 || start > to) continue;
            Matcher x = IGNORE.matcher(c.getContent());
            if (x.find() && List.of(x.group(1).trim().split("[,\\s]+")).contains(rule)) return true;
        }
        return false;
    }
}
