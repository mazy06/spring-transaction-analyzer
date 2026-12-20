package transactions;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

public final class Main {
    private static final String HELP = """
        Spring Transaction Analyzer : montre ce que fait vraiment chaque @Transactional d'un projet Spring.

          java -jar spring-transaction-analyzer.jar [PROJET] [options]

        --format F       text (par défaut), html, json ou github
        --output FICHIER écrit le rapport dans un fichier
        --since REF      n'affiche que les fichiers modifiés depuis cette branche ou ce commit Git
        --fail-on N      code de sortie 1 à partir de high (par défaut), medium, low, ou never
        --ignore REGLES  règles à ignorer, séparées par des virgules

        Pour ignorer une règle sur une méthode, ajoute un commentaire : tx-ignore TX007
        """;

    public static void main(String[] args) {
        System.exit(run(args, new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8), new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8)));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            String path = ".", format = "text", output = null, since = null, failOn = "high";
            Set<String> ignore = Set.of();
            for (int i = 0; i < args.length; i++) {
                if (args[i].matches("-h|--help")) { out.print(HELP); return 0; }
                if (!args[i].startsWith("--")) { path = args[i]; continue; }
                if (i + 1 == args.length) throw new IllegalArgumentException("Valeur manquante après " + args[i]);
                String v = args[++i];
                switch (args[i - 1]) {
                    case "--format" -> format = v;
                    case "--output" -> output = v;
                    case "--since" -> since = v;
                    case "--fail-on" -> failOn = v.toLowerCase(Locale.ROOT);
                    case "--ignore" -> ignore = Set.of(v.split("\\s*,\\s*"));
                    default -> throw new IllegalArgumentException("Option inconnue : " + args[i - 1]);
                }
            }
            if (!failOn.matches("high|medium|low|never")) throw new IllegalArgumentException("--fail-on attend high, medium, low ou never");
            Project project = new Project(Path.of(path));
            if (project.types.isEmpty()) throw new IllegalArgumentException("Aucune classe Java trouvée dans " + path);
            Set<String> skipped = ignore;
            Detector detector = new Detector(project);
            List<Finding> findings = detector.run().stream().filter(f -> !skipped.contains(f.rule())).toList();
            if (detector.summaries.isEmpty() && findings.isEmpty()) throw new IllegalArgumentException("Aucune méthode @Transactional trouvée dans " + path);
            if (since != null) { Set<String> changed = changed(Path.of(path), since); findings = findings.stream().filter(f -> changed.stream().anyMatch(c -> c.equals(f.file()) || c.endsWith("/" + f.file()))).toList(); }
            project.warnings.forEach(w -> err.println("Attention : " + w));
            String report = Report.render(format, Report.count(detector.summaries.size(), "méthode transactionnelle", "méthodes transactionnelles") + (since == null ? "" : ", modifiées depuis " + since), overview(project, detector, since), findings);
            if (output == null) out.print(report);
            else { Files.writeString(Path.of(output), report); out.println("Rapport : " + output + "\n" + Report.counts(findings)); }
            if (failOn.equals("never")) return 0;
            int limit = Finding.Severity.valueOf(failOn.toUpperCase(Locale.ROOT)).ordinal();
            return findings.stream().anyMatch(f -> f.severity().ordinal() <= limit) ? 1 : 0;
        } catch (IOException | RuntimeException e) {
            err.println("Erreur : " + (e instanceof NoSuchFileException ? "introuvable : " : "") + e.getMessage());
            return 2;
        }
    }

    private static String overview(Project p, Detector d, String since) {
        String name = p.base.getFileName() == null ? "" : p.base.getFileName().toString();
        return "\"project\":" + Report.quote(name) + ",\"since\":" + Report.quote(since == null ? "" : since) + ",\"classes\":" + p.types.size() + ",\"transactions\":" + d.summaries.stream()
            .map(s -> "{\"where\":" + Report.quote(s.method().label()) + ",\"type\":" + Report.quote(s.method().type.name) + ",\"file\":" + Report.quote(s.method().type.source.file()) + ",\"line\":" + s.method().line() + ",\"end\":" + s.method().node.getEnd().map(e -> e.line).orElse(0)
                + ",\"readOnly\":" + s.method().tx.readOnly() + ",\"propagation\":" + Report.quote(s.method().tx.propagation()) + ",\"onClass\":" + s.method().tx.onClass() + ",\"writes\":" + s.writes() + ",\"remote\":" + s.remote() + "}")
            .collect(Collectors.joining(",", "[", "]"));
    }

    private static Set<String> changed(Path path, String ref) throws IOException {
        if (ref.startsWith("-")) throw new IllegalArgumentException("Référence Git invalide : " + ref);
        File dir = (Files.isDirectory(path) ? path : path.toAbsolutePath().getParent()).toFile();
        Set<String> all = new HashSet<>(git(dir, "diff", "--name-only", "--diff-filter=d", ref, "--"));
        all.addAll(git(dir, "ls-files", "--others", "--exclude-standard", "--full-name"));
        return all;
    }

    private static Set<String> git(File dir, String... args) throws IOException {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "core.quotePath=false"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir).redirectErrorStream(true).start();
        String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try { if (p.waitFor() != 0) throw new IOException("git : " + s.strip()); } catch (InterruptedException e) { throw new IOException(e); }
        return s.lines().filter(l -> !l.isBlank()).collect(Collectors.toSet());
    }
}
