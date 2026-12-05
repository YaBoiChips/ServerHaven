package serverhaven.ui;

import serverhaven.core.Whitelist;

import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/** A text box plus list for building up a set of player names. */
public final class NameListEditor extends JPanel {
    private final DefaultListModel<String> model = new DefaultListModel<>();
    private final JList<String> list = new JList<>(model);
    private final JTextField input = new JTextField();
    private final ThemedButton addButton = new ThemedButton("Add", ThemedButton.Kind.PRIMARY);
    private final ThemedButton removeButton = new ThemedButton("Remove selected", ThemedButton.Kind.DEFAULT);
    private final JLabel message = new ClippedLabel(" ");
    private final JScrollPane scroll;

    private Consumer<List<String>> onAdd;
    private Consumer<List<String>> onRemove;

    public NameListEditor() {
        super(new BorderLayout(0, UiScale.scale(8)));
        setOpaque(false);

        input.setColumns(14);
        input.setToolTipText("A Minecraft username. Paste several separated by spaces or commas.");
        JPanel top = new JPanel(new BorderLayout(UiScale.scale(8), 0));
        top.setOpaque(false);
        top.add(input, BorderLayout.CENTER);
        top.add(addButton, BorderLayout.EAST);

        message.setFont(message.getFont().deriveFont(UiScale.scale(11.5f)));
        message.setForeground(Theme.WARN);
        JPanel north = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        north.setOpaque(false);
        north.add(top, BorderLayout.NORTH);
        north.add(message, BorderLayout.SOUTH);

        list.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        scroll = new JScrollPane(list);
        scroll.setPreferredSize(UiScale.dim(200, 120));

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setOpaque(false);
        bottom.add(removeButton, BorderLayout.EAST);

        add(north, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);

        input.addActionListener(e -> addFromInput());
        addButton.addActionListener(e -> addFromInput());
        removeButton.addActionListener(e -> removeSelected());
        list.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "remove");
        list.getActionMap().put("remove", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                removeSelected();
            }
        });
    }

    /** Handlers called instead of changing the list directly. */
    public void setHandlers(Consumer<List<String>> onAdd, Consumer<List<String>> onRemove) {
        this.onAdd = onAdd;
        this.onRemove = onRemove;
    }

    public List<String> getNames() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < model.size(); i++) {
            out.add(model.get(i));
        }
        return out;
    }

    public void setNames(Collection<String> names) {
        List<String> sorted = new ArrayList<>(names);
        sorted.sort(Comparator.comparing(String::toLowerCase));
        model.clear();
        sorted.forEach(model::addElement);
    }

    public void showMessage(String text) {
        message.setText(text.isEmpty() ? " " : text);
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        input.setEnabled(enabled);
        addButton.setEnabled(enabled);
        removeButton.setEnabled(enabled);
        list.setEnabled(enabled);
        if (!enabled) {
            showMessage("");
        }
    }

    private void addFromInput() {
        String text = input.getText().strip();
        if (text.isEmpty()) {
            return;
        }
        List<String> valid = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        for (String token : text.split("[\\s,;]+")) {
            if (token.isEmpty()) {
                continue;
            }
            if (Whitelist.isValidName(token)) {
                valid.add(token);
            } else {
                invalid.add(token);
            }
        }
        if (!invalid.isEmpty()) {
            showMessage("\"" + invalid.get(0) + "\" isn't a valid username. Use 3-16 letters, numbers or _.");
            if (valid.isEmpty()) {
                return;
            }
        } else {
            showMessage("");
        }

        if (onAdd != null) {
            onAdd.accept(valid);
        } else {
            List<String> all = getNames();
            for (String name : valid) {
                if (all.stream().noneMatch(n -> n.equalsIgnoreCase(name))) {
                    all.add(name);
                }
            }
            setNames(all);
        }
        input.setText("");
        input.requestFocusInWindow();
    }

    private void removeSelected() {
        List<String> selected = list.getSelectedValuesList();
        if (selected.isEmpty()) {
            return;
        }
        if (onRemove != null) {
            onRemove.accept(selected);
        } else {
            List<String> all = getNames();
            all.removeAll(selected);
            setNames(all);
        }
    }
}
