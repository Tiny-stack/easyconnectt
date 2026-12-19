package com.easyconnect.pcserver.ui;

import com.easyconnect.pcserver.browse.BrowseSettings;
import com.easyconnect.pcserver.pairing.Pairing;
import com.easyconnect.pcserver.pairing.TrustedDevices;
import com.easyconnect.pcserver.server.ServerListener;
import com.easyconnect.pcserver.transfer.ReceiveLimit;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.DefaultListModel;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Font;
import java.io.IOException;
import java.nio.file.Path;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

/**
 * Minimal, friendly control window: shows the pairing QR, a live status line,
 * and a shortcut to the received-files folder. All mutators marshal onto the
 * Swing thread so {@link ServerListener} callbacks can arrive from any thread.
 */
public final class MainWindow implements ServerListener {

    private final Pairing pairing;
    private final Path filesDir;
    private final Runnable onQuit;
    private final Consumer<Path> onSendFile;
    private final TrustedDevices trusted;
    private final Runnable onTrustChanged;
    private final ReceiveLimit receiveLimit;
    private final BrowseSettings browseSettings;

    private JFrame frame;
    private JLabel statusLabel;
    private JLabel hintLabel;
    private JLabel titleLabel;
    private JButton sendToPhoneButton; // enabled only while a phone is connected

    // The center swaps between the pairing QR (before a phone connects) and a
    // "connected" confirmation (after), so a stale QR isn't left on screen.
    private CardLayout centerCards;
    private JPanel center;
    private static final String CARD_QR = "qr";
    private static final String CARD_CONNECTED = "connected";

    public MainWindow(Pairing pairing, Path filesDir, Runnable onQuit, Consumer<Path> onSendFile,
                      TrustedDevices trusted, Runnable onTrustChanged,
                      ReceiveLimit receiveLimit, BrowseSettings browseSettings) {
        this.pairing = pairing;
        this.filesDir = filesDir;
        this.onQuit = onQuit;
        this.onSendFile = onSendFile;
        this.trusted = trusted;
        this.onTrustChanged = onTrustChanged;
        this.receiveLimit = receiveLimit;
        this.browseSettings = browseSettings;
    }

    public void show() {
        SwingUtilities.invokeLater(this::build);
    }

    private void build() {
        frame = new JFrame("PC Remote — Server");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBorder(BorderFactory.createEmptyBorder(20, 24, 20, 24));
        root.setBackground(Color.WHITE);

        titleLabel = new JLabel("Scan to connect");
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 20f));
        titleLabel.setHorizontalAlignment(SwingConstants.CENTER);

        JLabel qr = new JLabel(new ImageIcon(pairing.qrImage(8, 4)));
        qr.setHorizontalAlignment(SwingConstants.CENTER);

        JPanel qrCard = new JPanel();
        qrCard.setBackground(Color.WHITE);
        qrCard.setLayout(new BoxLayout(qrCard, BoxLayout.Y_AXIS));
        qr.setAlignmentX(0.5f);
        qrCard.add(qr);

        // Connection confirmation shown in place of the QR once a phone pairs.
        JLabel check = new JLabel("✓", SwingConstants.CENTER);
        check.setFont(check.getFont().deriveFont(Font.BOLD, 72f));
        check.setForeground(new Color(0x2E, 0x7D, 0x32));
        check.setAlignmentX(0.5f);
        JLabel connectedText = new JLabel("Phone connected", SwingConstants.CENTER);
        connectedText.setFont(connectedText.getFont().deriveFont(Font.PLAIN, 16f));
        connectedText.setForeground(new Color(0x33, 0x33, 0x33));
        connectedText.setAlignmentX(0.5f);
        JPanel connectedCard = new JPanel();
        connectedCard.setBackground(Color.WHITE);
        connectedCard.setLayout(new BoxLayout(connectedCard, BoxLayout.Y_AXIS));
        connectedCard.add(javax.swing.Box.createVerticalGlue());
        connectedCard.add(check);
        connectedCard.add(javax.swing.Box.createVerticalStrut(8));
        connectedCard.add(connectedText);
        connectedCard.add(javax.swing.Box.createVerticalGlue());

        centerCards = new CardLayout();
        center = new JPanel(centerCards);
        center.setBackground(Color.WHITE);
        center.add(qrCard, CARD_QR);
        center.add(connectedCard, CARD_CONNECTED);

        statusLabel = new JLabel("Waiting for a device…", SwingConstants.CENTER);
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.PLAIN, 14f));

        hintLabel = new JLabel(pairing.host() + " : " + pairing.port(), SwingConstants.CENTER);
        hintLabel.setForeground(new Color(0x66, 0x66, 0x66));

        JButton openFolder = new JButton("Open received files");
        openFolder.addActionListener(e -> openFolder());

        // Send a PC file to the phone (saved to the phone's Downloads). Disabled
        // until a phone is connected; onClientConnected/Disconnected toggle it.
        JButton sendToPhone = new JButton("Send file to phone");
        sendToPhone.setEnabled(false);
        sendToPhone.addActionListener(e -> chooseAndSendFile());
        this.sendToPhoneButton = sendToPhone;

        JButton manageDevices = new JButton("Trusted devices…");
        manageDevices.addActionListener(e -> showTrustedDevices());

        JButton limit = new JButton(limitLabel());
        limit.addActionListener(e -> {
            chooseReceiveLimit();
            limit.setText(limitLabel());
        });

        JButton browsing = new JButton("File browsing…");
        browsing.addActionListener(e -> showBrowseSettings());

        // Window X = hide (daemon keeps running). This button stops the daemon.
        JButton quit = new JButton("Quit server");
        quit.addActionListener(e -> {
            if (onQuit != null) {
                onQuit.run();
            }
        });

        JPanel south = new JPanel();
        south.setBackground(Color.WHITE);
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
        statusLabel.setAlignmentX(0.5f);
        hintLabel.setAlignmentX(0.5f);
        openFolder.setAlignmentX(0.5f);
        sendToPhone.setAlignmentX(0.5f);
        quit.setAlignmentX(0.5f);
        manageDevices.setAlignmentX(0.5f);
        limit.setAlignmentX(0.5f);
        browsing.setAlignmentX(0.5f);
        south.add(statusLabel);
        south.add(javax.swing.Box.createVerticalStrut(4));
        south.add(hintLabel);
        south.add(javax.swing.Box.createVerticalStrut(10));
        south.add(openFolder);
        south.add(javax.swing.Box.createVerticalStrut(6));
        south.add(sendToPhone);
        south.add(javax.swing.Box.createVerticalStrut(6));
        south.add(manageDevices);
        south.add(javax.swing.Box.createVerticalStrut(6));
        south.add(limit);
        south.add(javax.swing.Box.createVerticalStrut(6));
        south.add(browsing);
        south.add(javax.swing.Box.createVerticalStrut(6));
        south.add(quit);

        root.add(titleLabel, BorderLayout.NORTH);
        root.add(center, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);

        frame.setContentPane(root);
        frame.setMinimumSize(new Dimension(360, 520));
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    private void openFolder() {
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(filesDir.toFile());
            }
        } catch (Exception e) {
            setStatus("Can't open folder: " + e.getMessage());
        }
    }

    private String limitLabel() {
        long mb = receiveLimit.megabytes();
        return "Max receive size: " + (mb > 0 ? mb + " MB" : "no limit");
    }

    /** Asks for the largest file to accept from the phone. */
    private void chooseReceiveLimit() {
        Object answer = JOptionPane.showInputDialog(frame,
                "Largest file to accept from the phone, in MB.\n0 means no limit.",
                "Max receive size", JOptionPane.PLAIN_MESSAGE, null, null,
                Long.toString(receiveLimit.megabytes()));
        if (answer == null) {
            return; // cancelled
        }
        try {
            long mb = Long.parseLong(answer.toString().strip());
            if (mb < 0 || mb > ReceiveLimit.MAX_MEGABYTES) {
                throw new NumberFormatException();
            }
            receiveLimit.setMegabytes(mb);
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(frame,
                    "Enter a whole number from 0 to " + ReceiveLimit.MAX_MEGABYTES + ".",
                    "Max receive size", JOptionPane.ERROR_MESSAGE);
        } catch (IOException e) {
            setStatus("Couldn't save the limit: " + e.getMessage());
        }
    }

    /** Whether, and where, the phone may browse and download this PC's files. */
    private void showBrowseSettings() {
        BrowseSettings.Snapshot now = browseSettings.read();
        Path[] root = {now.root()};

        JCheckBox enabled = new JCheckBox("Let my phone browse and download files from this PC",
                now.enabled());
        JLabel folder = new JLabel(root[0].toString());
        JButton change = new JButton("Change folder…");
        JCheckBox hidden = new JCheckBox("Include hidden files and folders (such as .ssh and .config)",
                now.showHidden());
        JLabel note = new JLabel("<html>Only your paired phone can do this, and only inside the "
                + "folder above. Files travel over your local network without encryption, so "
                + "turn this off on a Wi-Fi you don't trust.</html>");
        note.setForeground(new Color(0x66, 0x66, 0x66));

        Runnable save = () -> {
            try {
                browseSettings.write(new BrowseSettings.Snapshot(
                        enabled.isSelected(), root[0], hidden.isSelected()));
            } catch (IOException ex) {
                setStatus("Couldn't save the setting: " + ex.getMessage());
            }
            change.setEnabled(enabled.isSelected());
            hidden.setEnabled(enabled.isSelected());
        };
        enabled.addActionListener(e -> save.run());
        hidden.addActionListener(e -> {
            if (hidden.isSelected() && JOptionPane.showConfirmDialog(frame,
                    "Hidden folders often hold passwords, keys and browser data.\n"
                            + "Let the phone see and download them?",
                    "Hidden files", JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) {
                hidden.setSelected(false);
            }
            save.run();
        });
        change.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser(root[0].toFile());
            chooser.setDialogTitle("Folder the phone may browse");
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            Path picked = chooser.getSelectedFile().toPath();
            if (picked.getParent() == null && JOptionPane.showConfirmDialog(frame,
                    "That is a whole drive. The phone could download anything on it.\nUse it anyway?",
                    "Whole drive", JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) {
                return;
            }
            root[0] = picked;
            folder.setText(picked.toString());
            save.run();
        });

        JDialog dialog = new JDialog(frame, "File browsing", true);
        JButton close = new JButton("Close");
        close.addActionListener(e -> dialog.dispose());
        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        for (java.awt.Component c : new java.awt.Component[]{
                enabled, javax.swing.Box.createVerticalStrut(10),
                new JLabel("Folder the phone can see:"), folder, change,
                javax.swing.Box.createVerticalStrut(10), hidden,
                javax.swing.Box.createVerticalStrut(10), note,
                javax.swing.Box.createVerticalStrut(12), close}) {
            ((javax.swing.JComponent) c).setAlignmentX(0f);
            body.add(c);
        }
        change.setEnabled(now.enabled());
        hidden.setEnabled(now.enabled());
        dialog.setContentPane(body);
        dialog.setSize(460, 330);
        dialog.setLocationRelativeTo(frame);
        dialog.setVisible(true);
    }

    /** Lists remembered phones; lets the user forget one or all of them. */
    private void showTrustedDevices() {
        DefaultListModel<TrustedDevices.Device> model = new DefaultListModel<>();
        JList<TrustedDevices.Device> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        DateFormat fmt = DateFormat.getDateInstance(DateFormat.MEDIUM);
        list.setCellRenderer((l, d, i, sel, focus) -> {
            JLabel row = new JLabel(d.name() + "  —  added "
                    + (d.addedMillis() > 0 ? fmt.format(new Date(d.addedMillis())) : "unknown date"));
            row.setOpaque(true);
            row.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
            row.setBackground(sel ? l.getSelectionBackground() : l.getBackground());
            row.setForeground(sel ? l.getSelectionForeground() : l.getForeground());
            return row;
        });

        JLabel empty = new JLabel("No trusted devices. Scan the QR with the phone to add one.");
        empty.setHorizontalAlignment(SwingConstants.CENTER);
        JButton forgetOne = new JButton("Forget selected");
        JButton forgetAll = new JButton("Forget all");
        JButton close = new JButton("Close");

        Runnable reload = () -> {
            model.clear();
            List<TrustedDevices.Device> all = trusted.list();
            all.forEach(model::addElement);
            empty.setVisible(all.isEmpty());
            forgetAll.setEnabled(!all.isEmpty());
            forgetOne.setEnabled(false);
        };
        list.addListSelectionListener(e -> forgetOne.setEnabled(list.getSelectedValue() != null));
        forgetOne.addActionListener(e -> {
            TrustedDevices.Device d = list.getSelectedValue();
            if (d != null && confirm("Forget \"" + d.name() + "\"? It will have to scan the QR again.")) {
                trusted.revoke(d.id());
                onTrustChanged.run();
                reload.run();
            }
        });
        forgetAll.addActionListener(e -> {
            if (confirm("Forget ALL trusted devices? Every phone will have to scan the QR again.")) {
                trusted.clear();
                onTrustChanged.run();
                reload.run();
            }
        });

        JDialog dialog = new JDialog(frame, "Trusted devices", true);
        close.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel();
        buttons.add(forgetOne);
        buttons.add(forgetAll);
        buttons.add(close);
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        body.add(empty, BorderLayout.NORTH);
        body.add(new JScrollPane(list), BorderLayout.CENTER);
        body.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(body);
        dialog.setSize(440, 320);
        dialog.setLocationRelativeTo(frame);
        reload.run();
        dialog.setVisible(true);
    }

    private boolean confirm(String message) {
        return JOptionPane.showConfirmDialog(frame, message, "Trusted devices",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
    }

    /** Pick a PC file and hand it to the daemon to push to the phone. */
    private void chooseAndSendFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Send file to phone");
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION && onSendFile != null) {
            setStatus("Sending " + chooser.getSelectedFile().getName() + " to phone…");
            onSendFile.accept(chooser.getSelectedFile().toPath());
        }
    }

    private void setSendEnabled(boolean enabled) {
        SwingUtilities.invokeLater(() -> {
            if (sendToPhoneButton != null) {
                sendToPhoneButton.setEnabled(enabled);
            }
        });
    }

    private void setStatus(String text) {
        SwingUtilities.invokeLater(() -> {
            if (statusLabel != null) {
                statusLabel.setText(text);
            }
        });
    }

    /** Swap the center between the QR and the "connected" confirmation. */
    private void showCard(String card, String title) {
        SwingUtilities.invokeLater(() -> {
            if (centerCards != null) {
                centerCards.show(center, card);
                titleLabel.setText(title);
            }
        });
    }

    // --- ServerListener ---

    @Override
    public void onListening(int port) {
        setStatus("Ready — waiting for a device…");
    }

    @Override
    public void onClientConnected(String remote) {
        showCard(CARD_CONNECTED, "Connected");
        setStatus("Connected: " + remote);
        setSendEnabled(true); // phone present -> allow PC->phone file send
    }

    @Override
    public void onClientRejected(String remote) {
        setStatus("Rejected (wrong code): " + remote);
    }

    @Override
    public void onClientDisconnected(String remote) {
        showCard(CARD_QR, "Scan to connect");
        setStatus("Disconnected — waiting for a device…");
        setSendEnabled(false);
    }

    @Override
    public void onFileReceived(Path file) {
        setStatus("Received: " + file.getFileName());
    }

    @Override
    public void onFileSent(Path file) {
        setStatus("Sent to phone: " + file.getFileName());
    }

    @Override
    public void onError(String message) {
        setStatus("Error: " + message);
    }
}
