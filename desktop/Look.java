package transactions;

import com.formdev.flatlaf.*;
import com.formdev.flatlaf.fonts.inter.FlatInterFont;
import com.formdev.flatlaf.fonts.jetbrains_mono.FlatJetBrainsMonoFont;
import java.awt.*;
import java.awt.geom.*;
import java.util.prefs.Preferences;
import javax.swing.*;

/** Themes, fonts, icons and the few painted components that give the window its style. */
final class Look {
    private static final Preferences PREFS = Preferences.userNodeForPackage(Look.class);

    private static final ImageIcon ICON = new ImageIcon(Look.class.getResource("/brand.png"));

    private Look() {}

    static void install() {
        FlatLaf.registerCustomDefaultsSource("theme");
        UIManager.put("defaultFont", INTER.deriveFont(13f));
        use(!"light".equals(PREFS.get("theme", "dark")));
    }

    static void use(boolean dark) {
        if (dark) FlatDarkLaf.setup(); else FlatLightLaf.setup();
    }

    static void toggle() {
        boolean dark = !FlatLaf.isLafDark();
        PREFS.put("theme", dark ? "dark" : "light");
        use(dark);
        FlatLaf.updateUI();
    }

    static Color color(String key) { return UIManager.getColor("hb." + key); }

    static Font font(int style, float size) { return (style == Font.BOLD ? BOLD : INTER).deriveFont(size); }

    static Font mono(int size) { return MONO.deriveFont((float) size); }

    /** Text whose color follows the theme. */
    static JLabel label(String text, String color, int style, float size) {
        return new JLabel(text) {
            @Override public void updateUI() { super.updateUI(); setFont(font(style, size)); setForeground(color(color)); }
        };
    }

    /** Rounded surface with a hairline border. */
    static final class Card extends JPanel {
        Card(LayoutManager l) { super(l); setOpaque(false); setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1)); }

        @Override protected void paintComponent(Graphics g) { fill(g, color("surface"), 14); }

        @Override protected void paintChildren(Graphics g) {
            super.paintChildren(g);
            Graphics2D g2 = smooth(g);
            // Square children would cover the corners: put the page color back, then draw the outline.
            Area corners = new Area(new Rectangle(0, 0, getWidth(), getHeight()));
            corners.subtract(new Area(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 14, 14)));
            g2.setColor(UIManager.getColor("Panel.background"));
            g2.fill(corners);
            g2.setColor(color("line"));
            g2.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1, getHeight() - 1, 14, 14));
            g2.dispose();
        }

        private void fill(Graphics g, Color c, int arc) {
            Graphics2D g2 = smooth(g);
            g2.setColor(c);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
            g2.dispose();
        }
    }

    static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g2;
    }

    /** Line icons drawn on a 16-unit grid, in the color of their button. */
    enum Glyph implements Icon {
        THEME, FOLDER, COPY;

        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }

        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = smooth(g);
            g2.translate(x, y);
            g2.setColor(c.isEnabled() ? UIManager.getColor("Label.foreground") : UIManager.getColor("Label.disabledForeground"));
            g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (this) {
                case THEME -> {
                    if (FlatLaf.isLafDark()) {
                        g2.draw(new Ellipse2D.Double(5, 5, 6, 6));
                        for (int i = 0; i < 8; i++) { double a = i * Math.PI / 4; g2.draw(new Line2D.Double(8 + 5 * Math.cos(a), 8 + 5 * Math.sin(a), 8 + 6.6 * Math.cos(a), 8 + 6.6 * Math.sin(a))); }
                    } else {
                        Area moon = new Area(new Ellipse2D.Double(2, 2, 12, 12));
                        moon.subtract(new Area(new Ellipse2D.Double(6.5, 0, 11, 11)));
                        g2.draw(moon);
                    }
                }
                case FOLDER -> path(g2, true, 1.5, 12.8, 1.5, 3.5, 6, 3.5, 7.6, 5.2, 14.5, 5.2, 14.5, 12.8);
                case COPY -> { g2.draw(new RoundRectangle2D.Double(5.5, 5.5, 8.5, 8.5, 2.5, 2.5)); path(g2, false, 3.5, 10.5, 2, 10.5, 2, 2, 10.5, 2, 10.5, 3.5); }
            }
            g2.dispose();
        }

        private static void path(Graphics2D g, boolean close, double... p) {
            Path2D s = new Path2D.Double();
            s.moveTo(p[0], p[1]);
            for (int i = 2; i < p.length; i += 2) s.lineTo(p[i], p[i + 1]);
            if (close) s.closePath();
            g.draw(s);
        }
    }

    static Card pane(JLabel title, JComponent content, JComponent... tools) {
        Card c = new Card(new BorderLayout());
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.setBorder(BorderFactory.createEmptyBorder(4, 14, 4, 6));
        head.setPreferredSize(new Dimension(100, 42));
        head.add(title, BorderLayout.WEST);
        head.add(row(tools), BorderLayout.EAST);
        c.add(head, BorderLayout.NORTH);
        c.add(content);
        return c;
    }

    /** One accented button at a time: the next step. */
    static void primary(JButton b, boolean on) {
        b.putClientProperty("FlatLaf.style", on ? "background: $Button.default.background; foreground: $Button.default.foreground; hoverBackground: $Button.default.hoverBackground; pressedBackground: $Button.default.pressedBackground; borderWidth: 0" : null);
    }

    static JScrollPane scroll(JComponent c) {
        JScrollPane s = new JScrollPane(c);
        s.setBorder(BorderFactory.createEmptyBorder());
        return s;
    }

    // Load the bundled files directly. Some Java runtimes list registered fonts
    // but fall back to SansSerif when looking them up by family name.
    private static Font bundled(String file) {
        try (var stream = Look.class.getResourceAsStream("/com/formdev/flatlaf/fonts/" + file)) {
            return Font.createFont(Font.TRUETYPE_FONT, stream);
        } catch (java.io.IOException | FontFormatException ex) {
            throw new IllegalStateException("Police manquante ou invalide : " + file, ex);
        }
    }

    private static final Font INTER = bundled("inter/Inter-Regular.otf");
    private static final Font BOLD = bundled("inter/Inter-Bold.otf");
    private static final Font MONO = bundled("jetbrains_mono/JetBrainsMono-Regular.ttf");

    static JPanel row(JComponent... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        p.setOpaque(false);
        for (JComponent part : parts) p.add(part);
        return p;
    }

    static JPanel header(String title, JComponent center, Runnable refresh, JComponent... actions) {
        JButton theme = new JButton(Glyph.THEME);
        theme.setToolTipText("Changer de thème");
        theme.getAccessibleContext().setAccessibleName("Changer de thème");
        theme.setPreferredSize(new Dimension(34, 32));
        theme.putClientProperty("JButton.buttonType", "toolBarButton");
        theme.addActionListener(e -> { toggle(); refresh.run(); });
        JLabel name = new JLabel(title, new ImageIcon(ICON.getImage().getScaledInstance(24, 24, Image.SCALE_SMOOTH)), SwingConstants.LEADING) {
            @Override public void updateUI() { super.updateUI(); setFont(font(Font.BOLD, 15)); }
        };
        name.setIconTextGap(8);
        name.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 12));
        JPanel bar = new JPanel(new BorderLayout(8, 0));
        bar.add(name, BorderLayout.WEST);
        if (center != null) bar.add(center);
        JPanel buttons = row(actions);
        buttons.add(theme);
        bar.add(buttons, BorderLayout.EAST);
        return bar;
    }

    static JPanel layout(JPanel header, String hint, JPanel actions, JComponent body, JComponent status) {
        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBorder(BorderFactory.createEmptyBorder(14, 16, 10, 16));
        JPanel top = new JPanel(new BorderLayout(0, 10));
        top.add(header, BorderLayout.NORTH);
        JPanel commands = new JPanel(new BorderLayout(8, 0));
        JLabel help = label(hint, "muted", Font.PLAIN, 13);
        help.setToolTipText(hint);
        commands.add(help);
        commands.add(actions, BorderLayout.EAST);
        top.add(commands);
        content.add(top, BorderLayout.NORTH);
        content.add(body);
        content.add(status, BorderLayout.SOUTH);
        return content;
    }

    static JButton copy(JTextArea text) {
        JButton copy = new JButton("Copier", Glyph.COPY);
        copy.putClientProperty("JButton.buttonType", "toolBarButton");
        copy.addActionListener(e -> {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                    new java.awt.datatransfer.StringSelection(text.getText()), null);
                copy.setText("Copié");
                Timer timer = new Timer(1400, event -> copy.setText("Copier"));
                timer.setRepeats(false);
                timer.start();
            } catch (IllegalStateException | SecurityException ex) {
                text.requestFocusInWindow();
                text.selectAll();
            }
        });
        return copy;
    }

    static void console(JTextArea area) {
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBackground(color("surface"));
        area.setForeground(UIManager.getColor("TextArea.foreground"));
        area.setFont(mono(13));
        area.setSelectionColor(color("editor.selection"));
        area.setMargin(new Insets(6, 14, 12, 14));
    }

    static void show(JFrame frame, JPanel content, JButton run) {
        frame.setIconImage(ICON.getImage());
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setContentPane(content);
        frame.getRootPane().setDefaultButton(run);
        frame.setMinimumSize(new Dimension(920, 480));
        frame.pack();
        frame.setSize(1000 + frame.getInsets().left + frame.getInsets().right,
                      640 + frame.getInsets().top + frame.getInsets().bottom);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    // Render the actual Swing content with the runtime and fonts bundled by jpackage.
    static void check(java.util.function.Function<JRootPane, JPanel> factory) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            install();
            for (boolean dark : new boolean[]{true, false}) {
                use(dark);
                JRootPane panel = new JRootPane();
                panel.setContentPane(factory.apply(panel));
                panel.setSize(1000, 640);
                layoutTree(panel);
                if (FlatLaf.isLafDark() != dark ||
                    !new Color(dark ? 0x131C30 : 0xFFFFFF).equals(color("surface")) ||
                    !new Color(dark ? 0xFCA311 : 0xA35F00).equals(color("accent")) ||
                    !font(Font.PLAIN,13).getFamily().equals(FlatInterFont.FAMILY) ||
                    !mono(13).getFamily().equals(FlatJetBrainsMonoFont.FAMILY) || ICON.getIconWidth() <= 0)
                    throw new AssertionError("Thème ou polices manquants");
                var image = new java.awt.image.BufferedImage(1000, 640, java.awt.image.BufferedImage.TYPE_INT_RGB);
                Graphics2D g = image.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                panel.printAll(g);
                g.dispose();
                try {
                    var path = java.nio.file.Files.createDirectories(java.nio.file.Path.of("target/ui-check"));
                    javax.imageio.ImageIO.write(image, "png", path.resolve(dark ? "dark.png" : "light.png").toFile());
                } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }
        });
        System.out.println("FlatLaf, Inter, JetBrains Mono et les deux palettes vérifiés.");
    }

    private static void layoutTree(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) if (child instanceof Container nested) layoutTree(nested);
    }
}
