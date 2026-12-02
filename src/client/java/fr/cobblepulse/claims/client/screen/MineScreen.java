package fr.cobblepulse.claims.client.screen;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Ecran d'une zone de minage (staff) : creation (profondeur), reglages (profondeur, heure, sortie), melange de blocs
 * en % (ajout par le selecteur de blocs, taux modifiables, preregalges), regeneration immediate et retrait.
 */
public class MineScreen extends BaseScreen {
    /** Ligne du melange en cours d'edition (cote client jusqu'a « Enregistrer le melange »). */
    public static final class Row {
        public String block;
        public double weight;

        Row(String block, double weight) {
            this.block = block;
            this.weight = weight;
        }
    }

    private JsonObject data;
    private final List<Row> rows = new ArrayList<>();
    private boolean dirty;
    private int selected = -1;
    private boolean presetsOpen;
    private boolean auto = true;
    private String armed;
    private long armedAt;

    public MineScreen(JsonObject data) {
        super("Zone de minage");
        this.maxW = 520;
        this.maxH = 320;
        this.data = data;
        loadRows();
    }

    public int claimId() {
        return claim().get("id").getAsInt();
    }

    public JsonObject data() {
        return data;
    }

    public List<Row> rows() {
        return rows;
    }

    public boolean dirty() {
        return dirty;
    }

    public void update(JsonObject o) {
        saveDrafts();
        boolean sameState = isMine() && o.has("isMine") && o.get("isMine").getAsBoolean();
        this.data = o;
        if (!dirty || !sameState) loadRows();
        if (!sameState) {
            drafts.clear();
            presetsOpen = false;
        }
        rebuildWidgets();
    }

    private void loadRows() {
        rows.clear();
        dirty = false;
        selected = -1;
        if (!isMine()) return;
        JsonObject m = mine();
        auto = m.get("auto").getAsBoolean();
        for (JsonElement e : m.getAsJsonArray("composition")) {
            JsonObject r = e.getAsJsonObject();
            rows.add(new Row(r.get("block").getAsString(), r.get("weight").getAsDouble()));
        }
        drafts.remove("weight");
    }

    private JsonObject claim() {
        return data.getAsJsonObject("claim");
    }

    private JsonObject mine() {
        return data.getAsJsonObject("mine");
    }

    private boolean isMine() {
        return data.has("isMine") && data.get("isMine").getAsBoolean();
    }

    @Override
    protected String subtitle() {
        return claim().get("name").getAsString() + " · n°" + claimId() + " · " + UiKit.dimName(claim().get("dim").getAsString());
    }

    @Override
    protected String footer() {
        return "Sceau de bedrock (fond et murs) · casse libre dans le volume · pose : " + data.getAsJsonArray("allowedPlace").size() + " blocs autorisés";
    }

    // ------------------------------------------------------------------ outils

    static String fmt(double d) {
        if (Math.abs(d - Math.rint(d)) < 1e-9) return String.valueOf((long) Math.rint(d));
        String s = String.format(Locale.ROOT, "%.2f", d);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s.replace('.', ',');
    }

    static Double parse(String s) {
        try {
            return Double.parseDouble(s.trim().replace(',', '.').replace("%", "").trim());
        } catch (Exception e) {
            return null;
        }
    }

    static Block blockOf(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null) return null;
        return BuiltInRegistries.BLOCK.getOptional(rl).orElse(null);
    }

    static String blockName(String id) {
        Block b = blockOf(id);
        return b == null ? id : b.getName().getString();
    }

    static ItemStack icon(String id) {
        Block b = blockOf(id);
        if (b == null || b == Blocks.AIR || b.asItem() == Items.AIR) return new ItemStack(Items.BARRIER);
        return new ItemStack(b.asItem());
    }

    private double total() {
        double s = 0;
        for (Row r : rows) s += Math.max(0, r.weight);
        return s;
    }

    private boolean confirm(String key) {
        long now = System.currentTimeMillis();
        if (key.equals(armed) && now - armedAt < 4000) {
            armed = null;
            return true;
        }
        armed = key;
        armedAt = now;
        return false;
    }

    private String armedLabel(String key, String label) {
        return key.equals(armed) && System.currentTimeMillis() - armedAt < 4000 ? "Confirmer ?" : label;
    }

    /** Ajout depuis le selecteur (ou les tests) : taux par defaut 1 %, ou selection si deja present. */
    public void addBlock(String id) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).block.equals(id)) {
                select(i);
                return;
            }
        }
        rows.add(new Row(id, 1));
        dirty = true;
        select(rows.size() - 1);
    }

    public void select(int i) {
        saveDrafts();
        selected = i;
        drafts.put("weight", i >= 0 && i < rows.size() ? fmt(rows.get(i).weight) : "");
        rebuildWidgets();
    }

    private void applyWeight() {
        if (selected < 0 || selected >= rows.size()) return;
        Double v = parse(boxValue("weight"));
        if (v == null || v < 0) {
            showResult(false, "Taux invalide : un nombre (ex : 2,5).");
            return;
        }
        rows.get(selected).weight = v;
        dirty = true;
    }

    private void normalize() {
        double t = total();
        if (t <= 0) return;
        Row big = rows.get(0);
        double sum = 0;
        for (Row r : rows) {
            r.weight = Math.round(r.weight * 100 / t * 100) / 100.0;
            sum += r.weight;
            if (r.weight > big.weight) big = r;
        }
        // l'arrondi est reporte sur le plus gros taux : total exactement 100
        big.weight = Math.round((big.weight + 100 - sum) * 100) / 100.0;
        dirty = true;
        if (selected >= 0) drafts.put("weight", fmt(rows.get(selected).weight));
        rebuildWidgets();
    }

    public void saveComposition() {
        JsonArray list = new JsonArray();
        for (Row r : rows) {
            JsonObject o = new JsonObject();
            o.addProperty("block", r.block);
            o.addProperty("weight", r.weight);
            list.add(o);
        }
        dirty = false;
        send("mine_composition", args("id", claimId(), "list", list));
    }

    // ------------------------------------------------------------------ champs

    private int listBottom() {
        return py + ph - 18 - 38;
    }

    @Override
    protected void initWidgets() {
        int x = px + 6, y = py + 24;
        if (!isMine()) {
            box("ymin", x + 60, y + 82, 50, data.get("suggestMin").getAsString(), "Y bas", 6);
            box("ymax", x + 170, y + 82, 50, data.get("suggestMax").getAsString(), "Y haut", 6);
            return;
        }
        JsonObject m = mine();
        box("ymin", x + 50, y + 15, 44, m.get("yMin").getAsString(), "Y bas", 6).setVisible(!presetsOpen);
        box("ymax", x + 146, y + 15, 44, m.get("yMax").getAsString(), "Y haut", 6).setVisible(!presetsOpen);
        box("time", x + 50, y + 61, 44, m.get("time").getAsString(), data.get("defaultTime").getAsString(), 5).setVisible(!presetsOpen);
        int x1 = x + 206;
        EditBox wb = box("weight", x1 + 36, listBottom() + 4, 54, selected >= 0 && selected < rows.size() ? fmt(rows.get(selected).weight) : "", "%", 8);
        wb.setVisible(selected >= 0 && !presetsOpen);
        if (presetsOpen) {
            int ow = 300, oh = 210, ox = px + (pw - ow) / 2, oy = py + (ph - oh) / 2;
            box("presetName", ox + 8, oy + oh - 22, 150, "", "Nom du préréglage", 32);
        }
    }

    @Override
    protected void onEnter(EditBox b) {
        if (b == boxes.get("weight")) applyWeight();
        else if (b == boxes.get("presetName")) send("mine_preset_save", args("id", claimId(), "name", boxValue("presetName")));
    }

    // ------------------------------------------------------------------ rendu

    @Override
    protected void renderContent(GuiGraphics g, int mx, int my, float pt, int x, int y, int w, int h) {
        if (!isMine()) renderCreate(g, x, y, w, h);
        else {
            renderSettings(g, x, y, 200, h);
            renderComposition(g, mx, my, x + 206, y, w - 206, h);
        }
    }

    private void renderCreate(GuiGraphics g, int x, int y, int w, int h) {
        UiKit.panel(g, x, y, w, h, UiKit.CARD, UiKit.BORDER);
        String[] lines = {"Créer une zone de minage sur « " + claim().get("name").getAsString() + " » (" + (claim().get("maxX").getAsInt() - claim().get("minX").getAsInt() + 1)
                + " × " + (claim().get("maxZ").getAsInt() - claim().get("minZ").getAsInt() + 1) + " blocs).",
                "Le volume (intérieur du claim, de Y bas à Y haut) est rempli du mélange par défaut, modifiable ensuite.",
                "Un sceau de bedrock l'entoure : fond en Y bas − 1 et murs sur le pourtour du claim. Rien ne se creuse plus bas.",
                "Tout ce qui se trouve dans ce volume est remplacé. Régénération chaque jour (heure réglable)."};
        int ly = y + 6;
        boolean first = true;
        for (String l : lines) {
            for (var part : font.split(net.minecraft.network.chat.Component.literal(l), w - 12)) {
                if (ly > y + 58) break;
                g.drawString(font, part, x + 6, ly, first ? UiKit.TEXT : UiKit.MUTED, false);
                ly += 10;
            }
            first = false;
        }
        g.drawString(font, "Profondeur", x + 6, y + 70, UiKit.GOLD, false);
        g.drawString(font, "Y bas", x + 6, y + 86, UiKit.TEXT, false);
        g.drawString(font, "Y haut", x + 120, y + 86, UiKit.TEXT, false);
        g.drawString(font, trim("Monde : Y " + (data.get("minBuild").getAsInt() + 1) + " à " + (data.get("maxBuild").getAsInt() - 1)
                + " · proposé : 40 blocs sous vos pieds", w - 240), x + 230, y + 86, UiKit.DIM, false);
        Integer lo = intBox("ymin"), hi = intBox("ymax");
        if (lo != null && hi != null && hi >= lo) {
            long vol = (long) (claim().get("maxX").getAsInt() - claim().get("minX").getAsInt() + 1) * (claim().get("maxZ").getAsInt() - claim().get("minZ").getAsInt() + 1) * (hi - lo + 2);
            g.drawString(font, "Épaisseur " + (hi - lo + 1) + " blocs · " + vol + " blocs posés", x + 6, y + 104, UiKit.DIM, false);
        }
        String blocker = data.get("blocker").getAsString();
        if (!blocker.isEmpty()) g.drawString(font, trim("⚠ " + blocker, w - 12), x + 6, y + 118, UiKit.WARN, false);
        button(g, x + 6, y + 136, 180, 16, armedLabel("create", "Créer la zone de minage"), UiKit.GOLD, true, () -> {
            if (confirm("create")) send("mine_create", args("id", claimId(), "yMin", boxValue("ymin"), "yMax", boxValue("ymax")));
        }, "Remplace tout le volume : cliquez deux fois pour confirmer");
    }

    private Integer intBox(String k) {
        try {
            return Integer.parseInt(boxValue(k).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private void renderSettings(GuiGraphics g, int x, int y, int w, int h) {
        JsonObject m = mine();
        UiKit.panel(g, x, y, w, h, UiKit.CARD, UiKit.BORDER);
        g.drawString(font, "Profondeur", x + 6, y + 4, UiKit.GOLD, false);
        g.drawString(font, "Y bas", x + 6, y + 18, UiKit.TEXT, false);
        g.drawString(font, "Y haut", x + 102, y + 18, UiKit.TEXT, false);
        Integer lo = intBox("ymin"), hi = intBox("ymax");
        g.drawString(font, lo != null && hi != null && hi >= lo ? "Épaisseur " + (hi - lo + 1) + " · fond bedrock en Y " + (lo - 1) : "Hauteurs invalides",
                x + 6, y + 34, lo != null && hi != null && hi >= lo ? UiKit.DIM : UiKit.ERROR, false);
        g.drawString(font, "Régénération", x + 6, y + 50, UiKit.GOLD, false);
        g.drawString(font, "Heure", x + 6, y + 64, UiKit.TEXT, false);
        button(g, x + 100, y + 61, 94, 14, auto ? "Chaque jour" : "Manuelle", auto ? UiKit.OK : UiKit.MUTED, true, () -> auto = !auto,
                "Fuseau : " + data.get("timezone").getAsString());
        button(g, x + 6, y + 80, 188, 14, "Enregistrer profondeur et heure", UiKit.ACCENT, true,
                () -> send("mine_update", args("id", claimId(), "yMin", boxValue("ymin"), "yMax", boxValue("ymax"), "time", boxValue("time"), "auto", auto)), null);
        g.drawString(font, "Sortie", x + 6, y + 102, UiKit.GOLD, false);
        g.drawString(font, trim(m.get("exit").getAsString(), w - 50), x + 46, y + 102, UiKit.TEXT, false);
        button(g, x + 6, y + 114, 92, 14, "Ma position", UiKit.ACCENT, true, () -> send("mine_exit", args("id", claimId())), "Joueurs présents pendant la régénération");
        button(g, x + 102, y + 114, 92, 14, "Centre", UiKit.MUTED, true, () -> send("mine_exit", args("id", claimId(), "clear", true)), "Au-dessus du centre de la mine");
        int sy = y + 136;
        if (m.get("running").getAsBoolean()) {
            double p = m.get("progress").getAsDouble();
            g.drawString(font, "Régénération : " + Math.round(p * 100) + " %", x + 6, sy, UiKit.WARN, false);
            g.fill(x + 6, sy + 11, x + w - 6, sy + 15, UiKit.BORDER);
            g.fill(x + 6, sy + 11, x + 6 + (int) ((w - 12) * p), sy + 15, UiKit.GOLD);
        } else {
            long next = m.get("nextIn").getAsLong();
            g.drawString(font, next >= 0 ? "Prochaine : dans " + UiKit.fmtDuration(next) : "Régénération manuelle", x + 6, sy, UiKit.TEXT, false);
            long last = m.get("lastRegen").getAsLong();
            g.drawString(font, "Dernière : " + (last > 0 ? new SimpleDateFormat("dd/MM HH:mm").format(new Date(last)) : "—"), x + 6, sy + 11, UiKit.DIM, false);
        }
        g.drawString(font, m.get("volume").getAsLong() + " blocs (sceau compris)", x + 6, sy + 24, UiKit.DIM, false);
        int by = y + h - 36;
        button(g, x + 6, by, 188, 14, armedLabel("regen", "Régénérer maintenant"), UiKit.GOLD, !m.get("running").getAsBoolean(), () -> {
            if (confirm("regen")) send("mine_regen", args("id", claimId()));
        }, "Les joueurs dans la mine sont déplacés à la sortie");
        button(g, x + 6, by + 18, 188, 14, armedLabel("remove", "Retirer la mine"), UiKit.ERROR, true, () -> {
            if (confirm("remove")) send("mine_remove", args("id", claimId()));
        }, "Le territoire reste, les blocs aussi ; plus de régénération");
    }

    private long lastPoll;

    private void renderComposition(GuiGraphics g, int mx, int my, int x, int y, int w, int h) {
        UiKit.panel(g, x, y, w, h, UiKit.CARD, UiKit.BORDER);
        double t = total();
        boolean hundred = Math.abs(t - 100) < 0.005;
        g.drawString(font, "Mélange", x + 6, y + 4, UiKit.GOLD, false);
        int bw = font.width("Préréglages…") + 12;
        button(g, x + w - 6 - bw, y + 1, bw, 14, "Préréglages…", UiKit.VIOLET, true, () -> {
            saveDrafts();
            presetsOpen = true;
            rebuildWidgets();
        }, null);
        int aw = font.width("+ Ajouter un bloc") + 12;
        button(g, x + w - 10 - bw - aw, y + 1, aw, 14, "+ Ajouter un bloc", UiKit.OK, true, () -> {
            saveDrafts();
            minecraft.setScreen(new BlockPickerScreen(this));
        }, "Tous les blocs du jeu, vanilla et mods");
        int listY = y + 18, listH = listBottom() - listY - 2;
        int rowH = 20;
        int s = scrollArea("rows", x, listY, w, listH, rows.size() * rowH);
        g.enableScissor(x + 1, listY, x + w - 1, listY + listH);
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            int ry = listY + i * rowH - s;
            if (ry + rowH < listY || ry > listY + listH) continue;
            boolean sel = i == selected;
            boolean hov = UiKit.in(mx, my, x + 2, ry, w - 8, rowH - 2) && my >= listY && my < listY + listH;
            g.fill(x + 2, ry, x + w - 6, ry + rowH - 2, sel ? UiKit.CARD_ON : hov ? UiKit.CARD_HOVER : UiKit.PANEL);
            if (!presetsOpen) g.renderItem(icon(r.block), x + 4, ry + 1);
            boolean known = blockOf(r.block) != null;
            String pc = fmt(r.weight) + " %";
            double share = t > 0 ? Math.round(r.weight * 100 / t * 100) / 100.0 : 0;
            String sh = hundred ? "" : "→ " + fmt(share) + " %";
            int right = x + w - 62;
            int textW = right - (x + 24) - Math.max(font.width(pc), font.width(sh)) - 6;
            g.drawString(font, trim(blockName(r.block), textW), x + 24, ry + 2, known ? UiKit.TEXT : UiKit.ERROR, false);
            g.drawString(font, trim(r.block, textW), x + 24, ry + 10, UiKit.DIM, false);
            g.drawString(font, pc, right - font.width(pc), ry + 2, UiKit.GOLD, false);
            if (!sh.isEmpty()) g.drawString(font, sh, right - font.width(sh), ry + 10, UiKit.DIM, false);
            int fi = i;
            if (ry >= listY && ry + rowH <= listY + listH + 2) {
                hit(x + 2, ry, right - x - 2, rowH - 2, () -> select(fi), null, null);
                button(g, x + w - 58, ry + 2, 15, 14, "−", UiKit.MUTED, true, () -> step(fi, -1), "−1 % (Maj : −0,1)");
                button(g, x + w - 41, ry + 2, 15, 14, "+", UiKit.MUTED, true, () -> step(fi, 1), "+1 % (Maj : +0,1)");
                button(g, x + w - 24, ry + 2, 15, 14, "✕", UiKit.ERROR, true, () -> removeRow(fi), "Retirer du mélange");
            }
        }
        g.disableScissor();
        scrollbar(g, "rows", x + w - 4, listY, listH, rows.size() * rowH);
        if (rows.isEmpty()) g.drawString(font, "Mélange vide : ajoutez des blocs.", x + 8, listY + 6, UiKit.DIM, false);
        int ey = listBottom() + 4;
        if (selected >= 0 && selected < rows.size()) {
            g.drawString(font, "Taux", x + 6, ey + 3, UiKit.TEXT, false);
            button(g, x + 94, ey, 24, 14, "OK", UiKit.OK, true, this::applyWeight, "Entrée valide aussi");
        } else g.drawString(font, trim("Cliquez une ligne pour son taux.", w - 150), x + 6, ey + 3, UiKit.DIM, false);
        int sw = font.width("Enregistrer") + 12, nw = font.width("→ 100 %") + 12;
        button(g, x + w - 6 - sw, ey, sw, 14, "Enregistrer", UiKit.OK, dirty && !rows.isEmpty(), this::saveComposition, "Appliqué à la prochaine régénération");
        button(g, x + w - 10 - sw - nw, ey, nw, 14, "→ 100 %", UiKit.ACCENT, !rows.isEmpty() && !hundred, this::normalize, "Ramener le total à 100 % (taux recalculés en proportion)");
        String tot = "Total " + fmt(t) + " %" + (hundred ? "" : " (appliqué en proportion)") + (dirty ? " · non enregistré" : "");
        g.drawString(font, trim(tot, w - 12), x + 6, ey + 20, hundred && !dirty ? UiKit.OK : UiKit.WARN, false);
        // rafraichissement pendant une regeneration
        if (isMine() && mine().get("running").getAsBoolean() && System.currentTimeMillis() - lastPoll > 1000) {
            lastPoll = System.currentTimeMillis();
            send("mine_open", args("id", claimId()));
        }
    }

    private void step(int i, int dir) {
        Row r = rows.get(i);
        double d = Screen.hasShiftDown() ? 0.1 : 1;
        r.weight = Math.max(0, Math.round((r.weight + dir * d) * 100) / 100.0);
        dirty = true;
        if (i == selected) {
            drafts.put("weight", fmt(r.weight));
            rebuildWidgets();
        }
    }

    private void removeRow(int i) {
        saveDrafts();
        rows.remove(i);
        dirty = true;
        selected = -1;
        drafts.remove("weight");
        rebuildWidgets();
    }

    // ------------------------------------------------------------------ preregalges (panneau modal)

    @Override
    protected void renderOverlay(GuiGraphics g, int mx, int my, float pt) {
        if (!presetsOpen || !isMine()) return;
        beginModal();
        int ow = 300, oh = 210, ox = px + (pw - ow) / 2, oy = py + (ph - oh) / 2;
        g.fill(0, 0, width, height, 0x66000000);
        UiKit.panel(g, ox, oy, ow, oh, 0xF8161C26, UiKit.ACCENT);
        g.drawString(font, "Préréglages de mélange", ox + 8, oy + 6, UiKit.GOLD, false);
        button(g, ox + ow - 16, oy + 4, 12, 12, "✕", UiKit.MUTED, true, () -> {
            presetsOpen = false;
            rebuildWidgets();
        }, null);
        JsonArray ps = data.getAsJsonArray("presets");
        int listY = oy + 20, listH = oh - 52, rowH = 18;
        int s = scrollArea("presets", ox, listY, ow, listH, ps.size() * rowH);
        g.enableScissor(ox + 1, listY, ox + ow - 1, listY + listH);
        for (int i = 0; i < ps.size(); i++) {
            JsonObject p = ps.get(i).getAsJsonObject();
            String name = p.get("name").getAsString();
            int ry = listY + i * rowH - s;
            g.fill(ox + 4, ry, ox + ow - 8, ry + rowH - 2, UiKit.CARD);
            int aw = font.width("Appliquer") + 10, dw = font.width("Suppr.") + 10;
            String size = p.get("size").getAsInt() + " blocs";
            g.drawString(font, trim(name, ow - 30 - aw - dw - font.width(size)), ox + 8, ry + 4, UiKit.TEXT, false);
            g.drawString(font, size, ox + ow - 16 - aw - dw - font.width(size), ry + 4, UiKit.DIM, false);
            if (ry >= listY && ry + rowH <= listY + listH + 2) {
                button(g, ox + ow - 12 - aw - dw, ry + 1, aw, 14, "Appliquer", UiKit.OK, true, () -> {
                    dirty = false;
                    presetsOpen = false;
                    send("mine_preset_apply", args("id", claimId(), "name", name));
                }, "Remplace le mélange de cette mine");
                button(g, ox + ow - 10 - dw, ry + 1, dw, 14, armedLabel("p:" + name, "Suppr."), UiKit.ERROR, true, () -> {
                    if (confirm("p:" + name)) send("mine_preset_delete", args("id", claimId(), "name", name));
                }, null);
            }
        }
        g.disableScissor();
        button(g, ox + 164, oy + oh - 22, ow - 172, 14, "Enregistrer", UiKit.ACCENT, true,
                () -> send("mine_preset_save", args("id", claimId(), "name", boxValue("presetName"))), "Le mélange enregistré de cette mine (pas les modifications en cours)");
    }

    // ------------------------------------------------------------------ tests

    public void testSetBox(String key, String value) {
        EditBox b = boxes.get(key);
        if (b != null) b.setValue(value);
        else drafts.put(key, value);
    }

    public void testSelect(int i) {
        select(i);
    }

    public void testApplyWeight(String v) {
        testSetBox("weight", v);
        applyWeight();
    }

    public void testNormalize() {
        normalize();
    }

    public void testCreate() {
        send("mine_create", args("id", claimId(), "yMin", boxValue("ymin"), "yMax", boxValue("ymax")));
    }

    public void testSaveSettings(boolean daily) {
        auto = daily;
        send("mine_update", args("id", claimId(), "yMin", boxValue("ymin"), "yMax", boxValue("ymax"), "time", boxValue("time"), "auto", auto));
    }

    public void testOpenPresets(boolean open) {
        presetsOpen = open;
        rebuildWidgets();
    }

    public boolean presetsOpen() {
        return presetsOpen;
    }
}
