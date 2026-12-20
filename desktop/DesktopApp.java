package transactions;

import java.awt.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;

public final class DesktopApp {
    private static final String TITLE = "Spring Transaction Analyzer";
    private static final String SLUG = "spring-transaction-analyzer";
    private static final boolean ARCH = SLUG.equals("java-architecture-analyzer");
    private static final String HELP = switch (SLUG) {
        case "java-architecture-analyzer" -> "Sélectionnez un projet Java dont les classes ont déjà été compilées.";
        case "liquibase-migration-analyzer" -> "Sélectionnez le dossier contenant vos migrations Liquibase.";
        case "entity-schema-comparator" -> "Choisissez le dossier contenant vos entités JPA et vos migrations.";
        case "spring-security-endpoint-map" -> "Choisissez la racine du projet Spring contenant vos contrôleurs et les règles de sécurité.";
        case "tenant-leak-detector" -> "Choisissez la racine du projet qui contient vos entités et vos dépôts JPA.";
        default -> "Choisissez le projet Spring contenant vos services et vos méthodes transactionnelles.";
    };
    private JFrame window;
    private final JTextField folder = new JTextField();
    private final JTextArea output = new JTextArea(9,65);
    private final JButton select = new JButton("Choisir un dossier…");
    private final JButton run = new JButton("Analyser le projet");
    private final JButton open = new JButton("Ouvrir le rapport");
    private final JProgressBar busy = new JProgressBar();
    private Path report;

    private static String analyze(Path project, Path destination) throws IOException {
        if (!Files.isDirectory(project)) throw new IOException("Sélectionnez un dossier accessible.");
        List<String> args = new ArrayList<>(List.of(project.toAbsolutePath().toString()));
        if (!ARCH) args.addAll(List.of("--format","html"));
        args.addAll(List.of("--output", destination.toAbsolutePath().toString()));
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        try (PrintStream stream = new PrintStream(text,true,StandardCharsets.UTF_8)) {
            int code = Main.run(args.toArray(String[]::new),stream,stream);
            String summary = text.toString(StandardCharsets.UTF_8).trim();
            if (code > 1 || !Files.isRegularFile(destination) || Files.size(destination)==0)
                throw new IOException(summary.isBlank() ? "Le moteur n’a pas pu générer le rapport." : summary);
            return (code==1 ? "Analyse terminée avec des points à vérifier." : "Analyse terminée.") +
                   "\n\n"+summary;
        }
    }

    private void choose() {
        JFileChooser picker = new JFileChooser();
        picker.setDialogTitle("Dossier du projet");
        picker.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (picker.showOpenDialog(window)==JFileChooser.APPROVE_OPTION) {
            folder.setText(picker.getSelectedFile().getAbsolutePath());
            run.setEnabled(true);
            open.setEnabled(false);
            output.setText("Choisissez « Analyser le projet » pour enregistrer un rapport HTML.");
        }
    }

    private void generate() {
        Path source=Path.of(folder.getText());
        JFileChooser picker=new JFileChooser();
        picker.setDialogTitle("Enregistrer le rapport HTML");
        picker.setSelectedFile(new File(SLUG+".html"));
        if(picker.showSaveDialog(window)!=JFileChooser.APPROVE_OPTION) return;
        Path file=picker.getSelectedFile().toPath();
        if (!file.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".html"))
            file=file.resolveSibling(file.getFileName()+".html");
        final Path dest=file.toAbsolutePath();
        if (Files.exists(dest) && JOptionPane.showConfirmDialog(window,"Remplacer le fichier "+dest+" ?",
                TITLE,JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION) return;
        busy.setVisible(true); busy.setIndeterminate(true);
        select.setEnabled(false); run.setEnabled(false); open.setEnabled(false);
        output.setText("Analyse en cours…");
        new SwingWorker<String,Void>() {
            protected String doInBackground() throws Exception {
                Path temp=Files.createTempFile(dest.getParent(),".rapport-",".html");
                try {
                    String result=analyze(source,temp);
                    Files.move(temp,dest,StandardCopyOption.REPLACE_EXISTING);
                    return result.replace(temp.toString(),dest.toString());
                } finally { Files.deleteIfExists(temp); }
            }
            protected void done() {
                try {
                    output.setText(get()); report=dest; open.setEnabled(true);
                } catch(Exception e) {
                    Throwable problem=e.getCause()==null?e:e.getCause();
                    output.setText("Analyse interrompue\n\n"+problem.getMessage());
                }
                output.setCaretPosition(0);
                busy.setIndeterminate(false); busy.setVisible(false); select.setEnabled(true); run.setEnabled(true);
            }
        }.execute();
    }

    private JPanel content() {
        folder.setEditable(false);
        folder.putClientProperty("JTextField.placeholderText", "Dossier du projet");
        folder.getAccessibleContext().setAccessibleName("Dossier du projet");
        Look.primary(select, true);
        select.setIcon(Look.Glyph.FOLDER);
        JPanel header = Look.header(TITLE, folder, () -> Look.console(output), select);
        Look.console(output);
        output.setText("Sélectionnez un dossier puis lancez l’analyse pour obtenir le rapport HTML.");
        output.getAccessibleContext().setAccessibleName("Résultats de l’analyse");
        busy.setPreferredSize(new Dimension(100, 4));
        busy.setBorderPainted(false);
        busy.setVisible(false);
        JPanel reportPane = Look.pane(Look.label("Résultats de l’analyse", "muted", Font.BOLD, 12),
                Look.scroll(output), Look.copy(output));
        JPanel body = new JPanel(new BorderLayout(0, 6));
        body.add(reportPane);
        body.add(busy, BorderLayout.SOUTH);
        select.addActionListener(e -> choose());
        run.addActionListener(e -> generate());
        open.addActionListener(e -> {
            try { Desktop.getDesktop().browse(report.toUri()); }
            catch (Exception ex) { JOptionPane.showMessageDialog(window, "Ouvrez ce rapport dans votre navigateur :\n" + report); }
        });
        open.setEnabled(false);
        run.setEnabled(false);
        return Look.layout(header, HELP, Look.row(open, run), body,
                Look.label("Analyse locale · Les fichiers du projet restent sur cet appareil.", "muted", Font.PLAIN, 12));
    }

    private void show() {
        window = new JFrame(TITLE);
        JPanel panel = content();
        run.addPropertyChangeListener("enabled", e -> {
            if (run.isEnabled()) {
                Look.primary(select, false);
                Look.primary(run, true);
                window.getRootPane().setDefaultButton(run);
            }
        });
        Look.show(window, panel, select);
    }
    public static void main(String[] args) throws Exception {
        if (args.length==1 && "--self-test".equals(args[0])) {
            Path example=Path.of("examples/boutique");
            if (!Files.isDirectory(example)) example=Path.of("examples");
            Path report=Files.createTempFile("desktop-test-", ".html");
            try {
                analyze(example,report);
                if (!Files.readString(report).toLowerCase(java.util.Locale.ROOT).contains("<html"))
                    throw new IOException("Rapport HTML non généré");
                System.out.println("Rapport de test validé : "+Files.size(report)+" octets.");
            } finally { Files.deleteIfExists(report); }
            return;
        }
        if (args.length == 1 && "--check-ui".equals(args[0])) {
            Look.check(root -> {
                DesktopApp app = new DesktopApp();
                JPanel panel = app.content();
                root.setDefaultButton(app.select);
                return panel;
            });
            return;
        }
        System.setProperty("apple.awt.application.name", TITLE);
        SwingUtilities.invokeLater(() -> {
            Look.install();
            new DesktopApp().show();
        });
    }
}
