package fr.cobblepulse.claims.client.screen;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/** Selecteur de blocs pour le melange d'une mine : tous les blocs du jeu (vanilla et mods), recherche, filtre par mod. */
public class BlockPickerScreen extends BaseScreen {
    private record Entry(String id, String ns, String name, String key, ItemStack icon) {}

    private final MineScreen parent;
    private final List<Entry> all = new ArrayList<>();
    private final List<String> mods = new ArrayList<>();
    private int mod = -1;
    private boolean oresOnly;
    private List<Entry> shown = List.of();
    private String lastKey = "";

    public BlockPickerScreen(MineScreen parent) {
        super("Ajouter un bloc au mélange");
        this.parent = parent;
        this.maxW = 440;
        this.maxH = 300;
        TreeSet<String> ns = new TreeSet<>();
        for (Block b : BuiltInRegistries.BLOCK) {
            if (b == Blocks.AIR || b.asItem() == Items.AIR) continue;
            ResourceLocation rl = BuiltInRegistries.BLOCK.getKey(b);
            String name = b.getName().getString();
            all.add(new Entry(rl.toString(), rl.getNamespace(), name, UiKit.norm(name + " " + rl), new ItemStack(b.asItem())));
            ns.add(rl.getNamespace());
        }
        all.sort(Comparator.comparing((Entry e) -> !e.ns.equals("minecraft")).thenComparing(e -> e.ns).thenComparing(e -> e.name));
        mods.addAll(ns);
        mods.remove("minecraft");
        mods.add(0, "minecraft");
    }

    public MineScreen parent() {
        return parent;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    protected String footer() {
        return shown.size() + " bloc(s) · clic : ajouter au mélange (1 %) · Échap : retour";
    }

    @Override
    protected void initWidgets() {
        box("search", px + 6, py + 26, 170, "", "Rechercher (nom ou identifiant)…", 60);
    }

    private void refilter() {
        String q = UiKit.norm(boxValue("search")).trim();
        String key = q + "|" + mod + "|" + oresOnly;
        if (key.equals(lastKey)) return;
        lastKey = key;
        String ns = mod < 0 ? null : mods.get(mod);
        List<Entry> l = new ArrayList<>();
        for (Entry e : all) {
            if (ns != null && !e.ns.equals(ns)) continue;
            if (oresOnly && !e.id.contains("ore")) continue;
            if (!q.isEmpty() && !e.key.contains(q)) continue;
            l.add(e);
        }
        shown = l;
        scroll.put("blocks", 0);
    }

    @Override
    protected void renderContent(GuiGraphics g, int mx, int my, float pt, int x, int y, int w, int h) {
        refilter();
        int bx = x + 176;
        String label = "Mod : " + (mod < 0 ? "tous" : mods.get(mod));
        bx += button(g, bx, y + 2, 16, 14, "◂", UiKit.MUTED, true, () -> mod = mod <= -1 ? mods.size() - 1 : mod - 1, null) + 2;
        bx += button(g, bx, y + 2, Math.min(150, font.width(label) + 12), 14, label, UiKit.ACCENT, true, () -> mod = -1, "Clic : tous les mods") + 2;
        bx += button(g, bx, y + 2, 16, 14, "▸", UiKit.MUTED, true, () -> mod = mod >= mods.size() - 1 ? -1 : mod + 1, null) + 6;
        autoButton(g, bx, y + 2, oresOnly ? "Minerais : oui" : "Minerais : non", oresOnly ? UiKit.OK : UiKit.MUTED, true, () -> oresOnly = !oresOnly,
                "Seulement les blocs dont l'identifiant contient « ore »");
        int listY = y + 20, listH = h - 20, cols = 2, colW = (w - 6) / cols, rowH = 20;
        int rowsN = (shown.size() + cols - 1) / cols;
        int s = scrollArea("blocks", x, listY, w, listH, rowsN * rowH);
        g.enableScissor(x, listY, x + w, listY + listH);
        int first = Math.max(0, s / rowH * cols), last = Math.min(shown.size(), (s + listH) / rowH * cols + cols * 2);
        for (int i = first; i < last; i++) {
            Entry e = shown.get(i);
            int cx = x + (i % cols) * colW, ry = listY + (i / cols) * rowH - s;
            boolean hov = UiKit.in(mx, my, cx, ry, colW - 4, rowH - 2) && my >= listY && my < listY + listH;
            g.fill(cx, ry, cx + colW - 4, ry + rowH - 2, hov ? UiKit.CARD_ON : UiKit.CARD);
            g.renderItem(e.icon, cx + 2, ry + 1);
            g.drawString(font, trim(e.name, colW - 28), cx + 22, ry + 2, UiKit.TEXT, false);
            g.drawString(font, trim(e.id, colW - 28), cx + 22, ry + 10, UiKit.DIM, false);
            if (ry >= listY - 2 && ry + rowH <= listY + listH + 2) hit(cx, ry, colW - 4, rowH - 2, () -> pick(e.id), null, null);
        }
        g.disableScissor();
        scrollbar(g, "blocks", x + w - 3, listY, listH, rowsN * rowH);
        if (shown.isEmpty()) g.drawString(font, "Aucun bloc ne correspond.", x + 6, listY + 6, UiKit.DIM, false);
    }

    public void pick(String id) {
        minecraft.setScreen(parent);
        parent.addBlock(id);
    }

    // tests
    public int shownCount() {
        refilter();
        return shown.size();
    }

    public void testSearch(String q) {
        var b = boxes.get("search");
        if (b != null) b.setValue(q);
        else drafts.put("search", q);
    }

    public List<String> shownIds() {
        refilter();
        List<String> l = new ArrayList<>();
        for (Entry e : shown) l.add(e.id);
        return l;
    }
}
