package fbc;

import java.io.InputStream;
import java.util.Vector;

import javax.microedition.io.Connector;
import javax.microedition.io.HttpConnection;
import javax.microedition.lcdui.Choice;
import javax.microedition.lcdui.Command;
import javax.microedition.lcdui.CommandListener;
import javax.microedition.lcdui.Displayable;
import javax.microedition.lcdui.List;

/**
 * The browser view's page as a list of its controls (server /c): text
 * fields, code / PIN boxes, radio buttons, checkboxes, buttons. For login,
 * 2FA and Messenger's PIN on keypad phones, where a small radio button or a
 * PIN box is hard to reach with the D-pad. Selecting a field asks for its
 * text (FbMidlet.showControlInput, then /a op=fill); anything else is
 * pressed (/a op=pick). Fetched on its own thread; the list is built once
 * the reply is in.
 */
class ControlList implements Runnable, CommandListener {

    private final FbMidlet app;
    private final Command cmdBack = new Command("Back", Command.BACK, 1);
    private final Command cmdReload = new Command("Reload", Command.SCREEN, 2);
    private List list;
    // Per entry: key, kind (i p n r c b), flags (1 checked, 2 digits), label.
    private String[] keys;
    private char[] kinds;
    private int[] flags;
    private String[] labels;
    private String[] values;

    ControlList(FbMidlet app) {
        this.app = app;
    }

    private volatile boolean afterAction;

    /**
     * Reads the page and shows the list. afterAction: once the actions
     * queued before (a field just filled) are done, so the list shows the
     * page after them.
     */
    void open(boolean afterAction) {
        this.afterAction = afterAction;
        app.canvas.toast("Reading the page...");
        new Thread(this).start();
    }

    public void run() {
        if (afterAction) {
            long end = System.currentTimeMillis() + 15000;
            while (!app.net.idle() && System.currentTimeMillis() < end) {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        Vector rows = new Vector();
        String err = null;
        HttpConnection hc = null;
        InputStream in = null;
        try {
            String url = app.server + "/c?" + app.net.viewParams();
            hc = (HttpConnection) Connector.open(app.connUrl(url), Connector.READ, true);
            hc.setRequestMethod(HttpConnection.GET);
            if (hc.getResponseCode() != HttpConnection.HTTP_OK) {
                throw new Exception("HTTP " + hc.getResponseCode());
            }
            in = hc.openInputStream();
            byte[] data = Net.readAll(in, (int) hc.getLength());
            parse(Net.utf8(data, 0, data.length), rows);
        } catch (Throwable t) {
            err = t.getMessage();
        } finally {
            Net.close(in, hc);
        }
        if (err != null) {
            app.canvas.toast("Error: " + err);
            return;
        }
        if (rows.size() == 0) {
            app.canvas.toast("Nothing to choose on this page");
            return;
        }
        show(rows);
    }

    /** Lines "C key kind flags n label value" -> String[7] rows. */
    private static void parse(String body, Vector rows) {
        int start = 0;
        int n = body.length();
        while (start < n) {
            int end = body.indexOf('\n', start);
            if (end < 0) {
                end = n;
            }
            String[] f = new String[7];
            int k = 0;
            int s = start;
            while (k < 6) {
                int tab = body.indexOf('\t', s);
                if (tab < 0 || tab >= end) {
                    break;
                }
                f[k++] = body.substring(s, tab);
                s = tab + 1;
            }
            f[k++] = body.substring(s, end);
            start = end + 1;
            if (k >= 6 && "C".equals(f[0]) && f[2].length() > 0) {
                rows.addElement(f);
            }
        }
    }

    private void show(Vector rows) {
        int n = rows.size();
        keys = new String[n];
        kinds = new char[n];
        flags = new int[n];
        labels = new String[n];
        values = new String[n];
        String[] items = new String[n];
        for (int i = 0; i < n; i++) {
            String[] f = (String[]) rows.elementAt(i);
            keys[i] = f[1];
            kinds[i] = f[2].charAt(0);
            flags[i] = FbMidlet.parseInt(f[3], 0);
            int count = FbMidlet.parseInt(f[4], 0);
            labels[i] = f[5];
            values[i] = f[6] == null ? "" : f[6];
            items[i] = text(kinds[i], flags[i], count, labels[i], values[i]);
        }
        list = new List("Choose", Choice.IMPLICIT, items, null);
        list.addCommand(cmdBack);
        list.addCommand(cmdReload);
        list.setCommandListener(this);
        // Start on the first field still empty, else the first entry.
        for (int i = 0; i < n; i++) {
            if ("inp".indexOf(kinds[i]) >= 0 && values[i].length() == 0) {
                list.setSelectedIndex(i, true);
                break;
            }
        }
        // Only over the browser view: the login may be over meanwhile.
        if (app.display.getCurrent() == app.canvas) {
            app.display.setCurrent(list);
        }
    }

    /** One entry as the list shows it. */
    private static String text(char kind, int flags, int count, String label, String value) {
        boolean on = (flags & 1) != 0;
        switch (kind) {
            case 'r': return (on ? "(o) " : "( ) ") + label;
            case 'c': return (on ? "[x] " : "[ ] ") + label;
            case 'p': return label + ": " + (count > 0 ? stars(count) : "...");
            case 'n': return label + " (" + count + "): " + (value.length() > 0 ? value : "...");
            case 'i': return label + ": " + (value.length() > 0 ? value : "...");
            default: return "> " + label;
        }
    }

    private static String stars(int n) {
        StringBuffer sb = new StringBuffer();
        for (int i = 0; i < n && i < 12; i++) {
            sb.append('*');
        }
        return sb.toString();
    }

    public void commandAction(Command c, Displayable d) {
        if (c == cmdBack) {
            app.display.setCurrent(app.screen());
            return;
        }
        if (c == cmdReload) {
            app.display.setCurrent(app.screen());
            open(false);
            return;
        }
        // SELECT_COMMAND (or any other: the phone's select key).
        int i = list.getSelectedIndex();
        if (i < 0 || i >= keys.length) {
            return;
        }
        char kind = kinds[i];
        if (kind == 'i' || kind == 'p' || kind == 'n') {
            app.showControlInput(keys[i], labels[i], kind == 'p' || kind == 'n' ? "" : values[i],
                    kind == 'p', (flags[i] & 2) != 0);
        } else {
            app.display.setCurrent(app.screen());
            app.net.action("op=pick&k=" + Net.urlEncode(keys[i]));
        }
    }
}
