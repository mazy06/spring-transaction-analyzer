package transactions;

import com.github.javaparser.*;
import com.github.javaparser.ast.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.type.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Source code of a project: its classes, its transactions and who calls whom. */
final class Project {
    record Source(String file, CompilationUnit unit, List<Comment> comments) {}

    static final class Type {
        String name;
        Source source;
        ClassOrInterfaceDeclaration node;
        final Map<String, String> fields = new HashMap<>();
        final List<Method> methods = new ArrayList<>();

        boolean isInterface() { return node.isInterface(); }
    }

    /** What @Transactional asks for. */
    record Tx(AnnotationExpr at, boolean onClass, String propagation, boolean readOnly, String rollback) {
        /** The method runs in a transaction, its own or the one of its caller. */
        boolean open() { return !propagation.matches("SUPPORTS|NOT_SUPPORTED|NEVER"); }
        boolean separate() { return propagation.matches("REQUIRES_NEW|NOT_SUPPORTED|NEVER|NESTED"); }
    }

    static final class Method {
        Type type;
        MethodDeclaration node;
        Tx tx;
        /** Null when the annotation works; otherwise why Spring ignores it. */
        String ineffective;
        final List<Call> calls = new ArrayList<>(), callers = new ArrayList<>();

        private List<VariableDeclarator> locals;

        private List<VariableDeclarator> locals() { return locals == null ? locals = node.findAll(VariableDeclarator.class) : locals; }
        String label() { return type.name + "." + node.getNameAsString(); }
        boolean opens() { return tx != null && ineffective == null && tx.open(); }
        int line() { return node.getName().getBegin().map(b -> b.line).orElse(1); }
    }

    /** How a call runs: in the same thread, in another one, inside a TransactionTemplate, or later. */
    enum Mode { INLINE, THREAD, TEMPLATE, LATER }

    /** @param self made on the object itself, so without going through the Spring proxy */
    record Call(Method from, Node node, String name, String target, boolean self, Mode mode, List<Method> to) {
        int line() { return node.getBegin().map(b -> b.line).orElse(1); }
    }

    private static final Set<String> NOT_RELATIONAL = Set.of("MongoRepository", "ReactiveMongoRepository", "ReactiveCrudRepository", "R2dbcRepository", "ElasticsearchRepository", "RedisRepository", "KeyValueRepository", "CassandraRepository", "Neo4jRepository", "CouchbaseRepository");

    final Path base;
    final List<Source> sources = new ArrayList<>();
    final Map<String, Type> types = new TreeMap<>();
    final List<Method> methods = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();
    /** @EnableTransactionManagement(rollbackOn = ALL_EXCEPTIONS), since Spring 6.2. */
    boolean rollbackOnAll;

    private final Map<String, List<Type>> children = new HashMap<>();
    private final Map<String, AnnotationExpr> meta = new HashMap<>();

    Project(Path root) throws IOException {
        base = root.toRealPath();
        try (Stream<Path> all = Files.walk(base)) {
            List<Path> files = all.filter(p -> p.toString().endsWith(".java") && !skip(base.relativize(p))).sorted().toList();
            for (Object o : files.parallelStream().map(this::parse).toList()) if (o instanceof Source s) sources.add(s); else warnings.add((String) o);
        }
        for (Source s : sources) {
            s.unit.findAll(AnnotationDeclaration.class).forEach(a -> { AnnotationExpr t = get(a, "Transactional"); if (t != null) meta.put(a.getNameAsString(), t); });
            s.unit.findAll(ClassOrInterfaceDeclaration.class).forEach(c -> type(s, c));
            s.unit.findAll(AnnotationExpr.class).forEach(a -> { if (a.getName().getIdentifier().equals("EnableTransactionManagement") && a.toString().contains("ALL_EXCEPTIONS")) rollbackOnAll = true; });
        }
        for (Type t : types.values()) for (ClassOrInterfaceType p : parents(t)) children.computeIfAbsent(p.getNameAsString(), k -> new ArrayList<>()).add(t);
        for (Method m : methods) { m.tx = transaction(m); m.ineffective = m.tx == null || m.tx.onClass() ? null : ineffective(m.node); }
        for (Method m : methods) calls(m);
        for (Method m : methods) for (Call c : m.calls) c.to.forEach(t -> t.callers.add(c));
    }

    private Object parse(Path f) {
        String name = base.relativize(f).toString().replace('\\', '/');
        try {
            ParseResult<CompilationUnit> r = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setAttributeComments(false)).parse(f);
            if (r.isSuccessful() && r.getResult().isPresent()) return new Source(name, r.getResult().get(), r.getCommentsCollection().map(c -> List.copyOf(c.getComments())).orElse(List.of()));
        } catch (IOException e) { return "Fichier illisible, ignoré : " + name + " (" + e.getMessage() + ")"; }
        return "Fichier illisible, ignoré : " + name;
    }

    private static boolean skip(Path rel) {
        for (Path p : rel) if (p.toString().matches("target|build|out|node_modules|\\.git|\\.gradle|test|generated.*")) return true;
        return false;
    }

    private void type(Source s, ClassOrInterfaceDeclaration c) {
        if (types.containsKey(c.getNameAsString())) return;
        Type t = new Type();
        t.name = c.getNameAsString();
        t.source = s;
        t.node = c;
        for (FieldDeclaration f : c.getFields()) for (VariableDeclarator v : f.getVariables()) t.fields.put(v.getNameAsString(), simple(v.getType()));
        for (MethodDeclaration m : c.getMethods()) { Method x = new Method(); x.type = t; x.node = m; t.methods.add(x); methods.add(x); }
        types.put(t.name, t);
    }

    // ---- Annotations -----------------------------------------------------------------------

    static boolean has(NodeWithAnnotations<?> n, String... names) { return n.getAnnotations().stream().anyMatch(a -> List.of(names).contains(a.getName().getIdentifier())); }

    static AnnotationExpr get(NodeWithAnnotations<?> n, String annotation) { return n.getAnnotations().stream().filter(a -> a.getName().getIdentifier().equals(annotation)).findFirst().orElse(null); }

    /** Value of an annotation member; "value" also covers the short form. */
    static Expression member(AnnotationExpr a, String key) {
        if (a instanceof SingleMemberAnnotationExpr s) return key.equals("value") ? s.getMemberValue() : null;
        if (a instanceof NormalAnnotationExpr n) return n.getPairs().stream().filter(p -> p.getNameAsString().equals(key)).map(MemberValuePair::getValue).findFirst().orElse(null);
        return null;
    }

    private AnnotationExpr transactional(NodeWithAnnotations<?> n) {
        for (AnnotationExpr a : n.getAnnotations()) {
            String name = a.getName().getIdentifier();
            if (name.equals("Transactional")) return a;
            if (meta.containsKey(name)) return meta.get(name);
        }
        return null;
    }

    private Tx transaction(Method m) {
        AnnotationExpr a = transactional(m.node);
        if (a != null) return read(a, false);
        if (m.node.isPrivate() || m.node.isStatic()) return null;
        // Like Spring: the method on an interface, then the class and its parents, then the interfaces.
        for (Type i : ancestors(m.type)) if (i.isInterface()) for (Method x : i.methods) if (same(x.node, m.node) && transactional(x.node) != null) return read(transactional(x.node), false);
        if (m.node.isFinal()) return null;
        a = transactional(m.type.node);
        for (Type p : ancestors(m.type)) if (a == null) a = transactional(p.node);
        return a == null ? null : read(a, true);
    }

    private static Tx read(AnnotationExpr a, boolean onClass) {
        Expression p = member(a, "propagation"), r = member(a, "readOnly"), jakarta = member(a, "value");
        if (p == null && jakarta != null && jakarta.toString().contains("TxType")) p = jakarta;
        String rollback = Stream.of("rollbackFor", "rollbackForClassName", "rollbackOn").map(k -> member(a, k)).filter(Objects::nonNull).map(Object::toString).collect(Collectors.joining(" "));
        String text = p == null ? "REQUIRED" : p.toString();
        return new Tx(a, onClass, text.substring(text.lastIndexOf('.') + 1), r != null && r.toString().equals("true"), rollback);
    }

    private static String ineffective(MethodDeclaration m) {
        if (m.isPrivate()) return "privée";
        if (m.isStatic()) return "statique";
        if (m.isFinal()) return "finale";
        return has(m, "PostConstruct") ? "@PostConstruct" : null;
    }

    private static boolean same(MethodDeclaration a, MethodDeclaration b) { return a.getNameAsString().equals(b.getNameAsString()) && a.getParameters().size() == b.getParameters().size(); }

    // ---- Types -----------------------------------------------------------------------------

    private static List<ClassOrInterfaceType> parents(Type t) { List<ClassOrInterfaceType> l = new ArrayList<>(t.node.getExtendedTypes()); l.addAll(t.node.getImplementedTypes()); return l; }

    /** Parents known in the project, the closest first. */
    List<Type> ancestors(Type t) {
        Set<Type> seen = new LinkedHashSet<>();
        Deque<Type> todo = new ArrayDeque<>(List.of(t));
        while (!todo.isEmpty()) for (ClassOrInterfaceType p : parents(todo.remove())) { Type x = types.get(p.getNameAsString()); if (x != null && x != t && seen.add(x)) todo.add(x); }
        return List.copyOf(seen);
    }

    /** Is it a relational repository: Spring Data, or a name that says so when its source is elsewhere? */
    boolean repository(String type) {
        Type t = types.get(type);
        if (t == null) return type.matches("\\w+(Repository|Repo|Dao|DAO)");
        if (!t.isInterface()) return false;
        Set<String> names = Stream.concat(Stream.of(t), ancestors(t).stream()).flatMap(x -> parents(x).stream()).map(ClassOrInterfaceType::getNameAsString).collect(Collectors.toSet());
        return names.stream().noneMatch(NOT_RELATIONAL::contains) && names.stream().anyMatch(n -> n.endsWith("Repository")) || has(t.node, "RepositoryDefinition");
    }

    static String simple(com.github.javaparser.ast.type.Type t) { return t instanceof ClassOrInterfaceType c ? c.getNameAsString() : t.asString(); }

    /** Does this exception leave the transaction to commit? Null when its source is unknown. */
    Boolean checked(String exception) {
        if (exception.matches("Exception|Throwable|IOException|FileNotFoundException|UnsupportedEncodingException|MalformedURLException|SQLException|TimeoutException|ParseException|GeneralSecurityException|NoSuchAlgorithmException|InvalidKeyException|URISyntaxException"
            + "|InterruptedException|ExecutionException|ClassNotFoundException|CloneNotSupportedException|JsonProcessingException|MessagingException|JAXBException|SAXException|ParserConfigurationException|AddressException")) return true;
        Set<String> seen = new HashSet<>();
        for (Type t = types.get(exception); t != null && seen.add(t.name); t = types.get(t.node.getExtendedTypes(0).getNameAsString())) {
            if (t.node.getExtendedTypes().isEmpty()) return null;
            String parent = t.node.getExtendedTypes(0).getNameAsString();
            if (!types.containsKey(parent)) return parent.matches("RuntimeException|\\w*(?:State|Argument|Access|Status|Runtime|Persistence|NotFound)\\w*Exception|Error") ? Boolean.FALSE : checked(parent);
        }
        return null;
    }

    // ---- Calls -----------------------------------------------------------------------------

    /** Type of the object at the start of a chain such as client.post().uri(…).retrieve(). */
    String typeOf(Expression e, Method m) {
        while (true) {
            if (e instanceof EnclosedExpr x) e = x.getInner();
            else if (e instanceof CastExpr x) return simple(x.getType());
            else if (e instanceof ObjectCreationExpr x) return x.getType().getNameAsString();
            else if (e instanceof MethodCallExpr x && x.getScope().isPresent()) e = x.getScope().get();
            else break;
        }
        String name = e instanceof NameExpr n ? n.getNameAsString() : e instanceof FieldAccessExpr f && f.getScope() instanceof ThisExpr ? f.getNameAsString() : null;
        if (name == null) return e instanceof ThisExpr ? m.type.name : null;
        if (e instanceof NameExpr) {
            for (Parameter p : m.node.getParameters()) if (p.getNameAsString().equals(name)) return simple(p.getType());
            for (VariableDeclarator v : m.locals()) if (v.getNameAsString().equals(name)) return simple(v.getType()).equals("var") && v.getInitializer().isPresent() && !v.getInitializer().get().toString().contains(name) ? typeOf(v.getInitializer().get(), m) : simple(v.getType());
        }
        if (m.type.fields.containsKey(name)) return m.type.fields.get(name);
        for (Type t : ancestors(m.type)) if (t.fields.containsKey(name)) return t.fields.get(name);
        return Character.isUpperCase(name.charAt(0)) ? name : null;
    }

    private void calls(Method m) {
        if (m.node.getBody().isEmpty()) return;
        for (Node n : m.node.getBody().get().findAll(Node.class)) {
            Expression scope;
            String name;
            int count = -1;
            if (n instanceof MethodCallExpr c) { scope = c.getScope().orElse(null); name = c.getNameAsString(); count = c.getArguments().size(); }
            else if (n instanceof MethodReferenceExpr r) { scope = r.getScope(); name = r.getIdentifier(); }
            else continue;
            boolean self = scope == null || scope instanceof ThisExpr || scope instanceof SuperExpr;
            // save(x).forEach(…): only the first call is made on the known object.
            String target = self ? m.type.name : scope instanceof MethodCallExpr ? null : typeOf(scope, m);
            List<Method> to = target == null ? List.of() : find(target, name, count);
            if (scope == null && to.isEmpty()) continue;
            m.calls.add(new Call(m, n, name, target, self, mode(n, m), to));
        }
    }

    private List<Method> find(String type, String name, int count) {
        Type t = types.get(type);
        if (t == null) return List.of();
        List<Type> places = new ArrayList<>(List.of(t));
        places.addAll(ancestors(t));
        List<Method> out = new ArrayList<>();
        for (Type p : places) for (Method x : p.methods) if (out.isEmpty() && x.node.getNameAsString().equals(name) && (count < 0 || x.node.getParameters().size() == count || x.node.getParameters().stream().anyMatch(Parameter::isVarArgs))) out.add(x);
        // Through an interface or an abstract class, the code is in the children.
        if (!out.isEmpty() && out.get(0).node.getBody().isEmpty()) {
            Method declared = out.get(0);
            List<Method> bodies = descendants(declared.type).stream().flatMap(c -> c.methods.stream()).filter(x -> same(x.node, declared.node)).toList();
            if (!bodies.isEmpty()) return bodies;
        }
        return out;
    }

    private Set<Type> descendants(Type t) {
        Set<Type> seen = new LinkedHashSet<>();
        Deque<Type> todo = new ArrayDeque<>(List.of(t));
        while (!todo.isEmpty()) for (Type c : children.getOrDefault(todo.remove().name, List.of())) if (seen.add(c)) todo.add(c);
        return seen;
    }

    Mode mode(Node n, Method m) {
        for (Node p = n.getParentNode().orElse(null), child = n; p != null && p != m.node; child = p, p = p.getParentNode().orElse(null)) {
            if (p instanceof MethodDeclaration) return Mode.LATER;
            if (p instanceof ObjectCreationExpr o && o.getType().getNameAsString().equals("Thread")) return Mode.THREAD;
            if (!(p instanceof MethodCallExpr c) || c.getScope().isPresent() && c.getScope().get() == child) continue;
            String name = c.getNameAsString(), root = c.getScope().isPresent() ? Objects.toString(typeOf(c.getScope().get(), m), "") : "";
            // The argument itself is computed here; only a lambda or a reference runs elsewhere.
            if (!(child instanceof LambdaExpr || child instanceof MethodReferenceExpr)) continue;
            if (root.matches("Transaction(Template|Operations)")) return Mode.TEMPLATE;
            if (name.matches("runAsync|supplyAsync|submit|schedule\\w*|startVirtualThread|invokeLater") || name.matches("execute|start|then\\w+Async") && root.matches(".*(Executor|Service|Scheduler|Thread|Future).*") || c.getScope().map(Object::toString).orElse("").matches("(?s).*\\.parallel(Stream)?\\(\\).*")) return Mode.THREAD;
            if (name.matches("(?i).*after(commit|completion|transaction).*") || c.getScope().isEmpty() && m.type.node.getMethodsByName(name).stream().anyMatch(x -> x.toString().contains("registerSynchronization"))) return Mode.LATER;
        }
        return Mode.INLINE;
    }
}
