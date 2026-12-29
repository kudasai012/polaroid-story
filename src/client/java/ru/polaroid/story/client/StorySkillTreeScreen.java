package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.MathHelper;
import ru.polaroid.story.ModItems;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 3 Constellations with FIXED-SIZE dot stars (don't grow with zoom).
 * Smooth "fly-to" animation when clicking a constellation.
 * Faded constellation names in background.
 */
public final class StorySkillTreeScreen extends Screen {
    private static final int BG_TOP = 0xFF030408;
    private static final int BG_BOT = 0xFF080610;

    private static final int COMMON_WHITE = 0xFFE8E8F0;
    private static final int RARE_BLUE = 0xFF5799E6;
    private static final int EPIC_GOLD = 0xFFF0D040;
    private static final int MYTHIC_RED = 0xFFE2474A;

    private static final ItemStack CAMERA_ICON = new ItemStack(ModItems.CAMERA);
    private static final ItemStack BED_ICON = new ItemStack(Items.RED_BED);
    private static final ItemStack STAR_ICON = new ItemStack(Items.NETHER_STAR);
    private static final ItemStack HEART_ICON = new ItemStack(Items.POPPY);
    private static final ItemStack COMPASS_ICON = new ItemStack(Items.COMPASS);
    private static final ItemStack BLAZE_ICON = new ItemStack(Items.BLAZE_ROD);
    private static final ItemStack DRAGON_ICON = new ItemStack(Items.DRAGON_EGG);
    private static final ItemStack HOUSE_ICON = new ItemStack(Items.OAK_PLANKS);
    private static final ItemStack LANTERN_ICON = new ItemStack(Items.LANTERN);

    private static final int BG_STAR_COUNT = 300;
    private static final int SHOOTING_STAR_COUNT = 3;
    private final int[] bgStarX = new int[BG_STAR_COUNT];
    private final int[] bgStarY = new int[BG_STAR_COUNT];
    private final int[] bgStarBrightness = new int[BG_STAR_COUNT];
    private final long[] shootingStartMs = new long[SHOOTING_STAR_COUNT];
    private final double[] shootingAngle = new double[SHOOTING_STAR_COUNT];
    private final double[] shootingSpeed = new double[SHOOTING_STAR_COUNT];
    private final int[] shootingLength = new int[SHOOTING_STAR_COUNT];
    private final int[] shootingColor = new int[SHOOTING_STAR_COUNT];

    private double panX;
    private double panY;
    private double zoom = 1.0;
    private double targetZoom = 1.0;
    private double targetPanX = 0;
    private double targetPanY = 0;
    private boolean dragging;
    private double dragStartX;
    private double dragStartY;
    private double lastMouseX;
    private double lastMouseY;
    private boolean movedWhileDragging;

    private int hoveredConstellationIndex = -1;
    private int hoveredNodeIndex = -1;
    private long hoverStartTime = 0;

    private final List<Node> nodes = new ArrayList<>();
    private final List<Edge> edges = new ArrayList<>();
    private final List<Constellation> constellations = new ArrayList<>();

    public StorySkillTreeScreen() {
        super(Text.literal("Созвездия Polaroid"));
        initBgStars();
        buildConstellations();
    }

    private enum Status { LOCKED, UNLOCKED, COMPLETED }

    private enum Rarity {
        COMMON(COMMON_WHITE),
        RARE(RARE_BLUE),
        EPIC(EPIC_GOLD),
        MYTHIC(MYTHIC_RED);

        final int color;
        Rarity(int color) { this.color = color; }
    }

    private record Node(
            int id, int constellationIndex,
            float x, float y,
            Rarity rarity, String title, String hint, String description,
            ItemStack icon, Status status
    ) {}

    private record Edge(int from, int to) {}
    
    private record Constellation(
            String name, float centerX, float centerY,
            float labelOffsetY,
            List<Integer> nodeIds
    ) {}

    private void initBgStars() {
        Random rng = new Random(2026L);
        int[] palette = {0xFFFFFFFF, 0xFFB8D4FF, 0xFFFFE5A8};
        for (int i = 0; i < BG_STAR_COUNT; i++) {
            bgStarX[i] = -2000 + rng.nextInt(5000);
            bgStarY[i] = -1500 + rng.nextInt(3500);
            bgStarBrightness[i] = 0x30 + rng.nextInt(0x80);
        }
        for (int i = 0; i < SHOOTING_STAR_COUNT; i++) {
            shootingStartMs[i] = System.currentTimeMillis() + (long)(rng.nextDouble() * 15000.0);
            shootingAngle[i] = rng.nextDouble() * Math.PI * 2.0;
            shootingSpeed[i] = 200.0 + rng.nextDouble() * 250.0;
            shootingLength[i] = 40 + rng.nextInt(60);
            shootingColor[i] = palette[rng.nextInt(palette.length)] & 0x00FFFFFF;
        }
    }

    private void buildConstellations() {
        nodes.clear();
        edges.clear();
        constellations.clear();

        int nodeId = 0;

        // ============================================================
        // CONSTELLATION 0: "Lyra" — Page 1
        // Shape: Beautiful organic cluster (like actual Lyra constellation)
        // ============================================================
        List<Integer> lyraIds = new ArrayList<>();

        // Main parallelogram shape
        nodes.add(new Node(nodeId++, 0, -760, -240, Rarity.COMMON,
                "Первый кадр", "Сделайте первое совместное фото",
                "Один щелчок — и ваша история начинается.",
                CAMERA_ICON, Status.COMPLETED));
        lyraIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 0, -680, -260, Rarity.COMMON,
                "Дом мечты", "Постройте красивый дом вместе",
                "Каждый блок — кирпичик будущего.",
                HOUSE_ICON, Status.LOCKED));
        lyraIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 0, -660, -180, Rarity.COMMON,
                "Первая ночь", "Переживите первую ночь вместе",
                "Мы не знали, что будет завтра. Но мы были вместе.",
                LANTERN_ICON, Status.LOCKED));
        lyraIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 0, -740, -160, Rarity.RARE,
                "Тихая ночь", "Засыпание вместе",
                "Самый тёплый момент — когда мир замирает.",
                BED_ICON, Status.LOCKED));
        lyraIds.add(nodeId - 1);

        // Tail extending down
        nodes.add(new Node(nodeId++, 0, -720, -100, Rarity.RARE,
                "Сакура", "Сфотографируйтесь в биоме сакуры",
                "Лепестки падают, как снежинки весны.",
                HEART_ICON, Status.LOCKED));
        lyraIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 0, -700, -40, Rarity.RARE,
                "Сад воспоминаний", "Вырастите сад вместе",
                "Мы посадили не семена — мы посадили моменты.",
                HEART_ICON, Status.LOCKED));
        lyraIds.add(nodeId - 1);

        constellations.add(new Constellation("Lyra", -710, -180, -100, lyraIds));

        // Edges forming parallelogram + tail
        edges.add(new Edge(0, 1));
        edges.add(new Edge(1, 2));
        edges.add(new Edge(2, 3));
        edges.add(new Edge(3, 0));
        edges.add(new Edge(3, 4));
        edges.add(new Edge(4, 5));

        // ============================================================
        // CONSTELLATION 1: "Orion" — Page 2
        // Shape: Hourglass/bow-tie (like actual Orion)
        // ============================================================
        List<Integer> orionIds = new ArrayList<>();

        // Top shoulders
        nodes.add(new Node(nodeId++, 1, -60, -80, Rarity.RARE,
                "Подземное царство", "Спуститесь глубоко в шахту",
                "В темноте мы нашли не алмазы — мы нашли доверие.",
                COMPASS_ICON, Status.LOCKED));
        orionIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 1, 60, -80, Rarity.EPIC,
                "Танец под звёздами", "Отдохните под звёздами с музыкой",
                "Звёзды — наш оркестр, луна — наш свет.",
                STAR_ICON, Status.LOCKED));
        orionIds.add(nodeId - 1);

        // Belt (3 stars in a row)
        nodes.add(new Node(nodeId++, 1, -40, 0, Rarity.RARE,
                "Найти деревню", "Обнаружьте деревню жителей",
                "Первые соседи в нашем мире.",
                COMPASS_ICON, Status.LOCKED));
        orionIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 1, 0, 0, Rarity.RARE,
                "Океан возможностей", "Исследуйте океан",
                "Мы плыли не за сокровищами — мы плыли друг к другу.",
                COMPASS_ICON, Status.LOCKED));
        orionIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 1, 40, 0, Rarity.RARE,
                "Врата ада", "Постройте портал в Нижний мир",
                "Огонь и камень. Мы шагнули в неизвестность.",
                BLAZE_ICON, Status.LOCKED));
        orionIds.add(nodeId - 1);

        // Feet
        nodes.add(new Node(nodeId++, 1, -60, 80, Rarity.RARE,
                "Крепость Энда", "Найдите крепость",
                "Последний рубеж.",
                COMPASS_ICON, Status.LOCKED));
        orionIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 1, 60, 80, Rarity.EPIC,
                "Пламя Незера", "Сразитесь с иссушителем",
                "В аду жарко. Но рядом с тобой — не страшно.",
                BLAZE_ICON, Status.LOCKED));
        orionIds.add(nodeId - 1);

        constellations.add(new Constellation("Orion", 0, 0, -110, orionIds));

        // Edges: shoulders → belt → feet
        edges.add(new Edge(6, 8));
        edges.add(new Edge(7, 10));
        edges.add(new Edge(8, 9));
        edges.add(new Edge(9, 10));
        edges.add(new Edge(8, 11));
        edges.add(new Edge(10, 12));

        // ============================================================
        // CONSTELLATION 2: "Draco" — Page 3
        // Shape: Serpentine/dragon (like actual Draco constellation)
        // ============================================================
        List<Integer> dracoIds = new ArrayList<>();

        // Head
        nodes.add(new Node(nodeId++, 2, 620, 40, Rarity.RARE,
                "Портал в Энд", "Активируйте портал",
                "Тьма зовёт.",
                STAR_ICON, Status.LOCKED));
        dracoIds.add(nodeId - 1);

        // Body winding
        nodes.add(new Node(nodeId++, 2, 700, 20, Rarity.RARE,
                "Крепость Энда", "Найдите крепость",
                "Последний рубеж. За ним — конец или начало.",
                COMPASS_ICON, Status.LOCKED));
        dracoIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 2, 780, 40, Rarity.MYTHIC,
                "Падение дракона", "Убейте Эндер Дракона",
                "Крылья складываются. Мир вздыхает.",
                DRAGON_ICON, Status.LOCKED));
        dracoIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 2, 840, 80, Rarity.RARE,
                "Приручить дракона", "Получите яйцо дракона",
                "Трофей величайшей победы.",
                DRAGON_ICON, Status.LOCKED));
        dracoIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 2, 780, 140, Rarity.MYTHIC,
                "Все карточки", "Соберите все карточки",
                "Каждая карточка — глава. Вместе — это книга.",
                CAMERA_ICON, Status.LOCKED));
        dracoIds.add(nodeId - 1);

        nodes.add(new Node(nodeId++, 2, 700, 160, Rarity.MYTHIC,
                "Любовь", "Сфотографируйтесь с яйцом дракона",
                "Это не финал. Это начало каждой следующей главы.",
                DRAGON_ICON, Status.LOCKED));
        dracoIds.add(nodeId - 1);

        constellations.add(new Constellation("Draco", 740, 100, -90, dracoIds));

        // Serpentine edges
        edges.add(new Edge(13, 14));
        edges.add(new Edge(14, 15));
        edges.add(new Edge(15, 16));
        edges.add(new Edge(16, 17));
        edges.add(new Edge(17, 18));
    }

    @Override
    public boolean shouldPause() { return false; }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {}

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        // Smooth zoom/pan
        zoom += (targetZoom - zoom) * 0.12;
        panX += (targetPanX - panX) * 0.12;
        panY += (targetPanY - panY) * 0.12;

        context.fillGradient(0, 0, width, height, BG_TOP, BG_BOT);
        drawBgStarfield(context);
        drawShootingStars(context);

        // Detect hover
        long now = System.currentTimeMillis();
        hoveredConstellationIndex = -1;
        hoveredNodeIndex = -1;
        
        double cx = width * 0.5 + panX;
        double cy = height * 0.5 + panY;
        
        // Hit detection: FIXED 10px radius regardless of zoom
        for (int i = 0; i < nodes.size(); i++) {
            Node node = nodes.get(i);
            int nx = (int) Math.round(cx + node.x * zoom);
            int ny = (int) Math.round(cy + node.y * zoom);
            if (Math.hypot(mouseX - nx, mouseY - ny) <= 10) {
                hoveredNodeIndex = i;
                hoveredConstellationIndex = node.constellationIndex;
                if (hoverStartTime == 0) hoverStartTime = now;
                break;
            }
        }
        if (hoveredNodeIndex < 0) hoverStartTime = 0;

        // Draw constellation names (faded background labels)
        for (Constellation c : constellations) {
            int lx = (int) Math.round(cx + c.centerX * zoom);
            int ly = (int) Math.round(cy + (c.centerY + c.labelOffsetY) * zoom);
            int alpha = hoveredConstellationIndex >= 0 
                    ? (c.nodeIds.contains(hoveredNodeIndex) ? 0x60 : 0x20) 
                    : 0x25;
            int nameColor = (alpha << 24) | 0xFFFFFF;
            context.drawCenteredTextWithShadow(textRenderer, c.name, lx, ly, nameColor);
        }

        // Draw edges (dashed lines)
        for (Edge edge : edges) {
            Node a = nodes.get(edge.from);
            Node b = nodes.get(edge.to);
            boolean inHovered = hoveredConstellationIndex >= 0
                    && a.constellationIndex == hoveredConstellationIndex;
            
            int ax = (int) Math.round(cx + a.x * zoom);
            int ay = (int) Math.round(cy + a.y * zoom);
            int bx = (int) Math.round(cx + b.x * zoom);
            int by = (int) Math.round(cy + b.y * zoom);
            
            if (inHovered) {
                drawDashedLine(context, ax, ay, bx, by, 1, 0xAAFFFFFF, 4, 2);
            } else {
                drawDashedLine(context, ax, ay, bx, by, 1, 0x1AFFFFFF, 3, 2);
            }
        }

        // Draw nodes (FIXED SIZE dots — don't grow with zoom!)
        for (Node node : nodes) {
            boolean inHovered = hoveredConstellationIndex >= 0
                    && node.constellationIndex == hoveredConstellationIndex;
            boolean isThisNode = hoveredNodeIndex >= 0 && nodes.get(hoveredNodeIndex) == node;
            
            int nx = (int) Math.round(cx + node.x * zoom);
            int ny = (int) Math.round(cy + node.y * zoom);
            
            drawTinyStar(context, node, nx, ny, isThisNode, inHovered);
        }

        drawChrome(context);
        
        // Tooltip after 400ms hover
        if (hoveredNodeIndex >= 0 && now - hoverStartTime > 400) {
            drawCustomTooltip(context, nodes.get(hoveredNodeIndex), mouseX, mouseY);
        }
    }

    /** FIXED-SIZE star: always 2-3 pixels regardless of zoom level. */
    private void drawTinyStar(DrawContext context, Node node, int x, int y, 
                               boolean isHoveredNode, boolean inHoveredConstellation) {
        int color = node.rarity.color;
        if (node.status == Status.LOCKED) {
            int r = (color >> 16) & 0xFF;
            int g = (color >> 8) & 0xFF;
            int b = color & 0xFF;
            r = Math.max(60, (int)(r * 0.35));
            g = Math.max(60, (int)(g * 0.35));
            b = Math.max(60, (int)(b * 0.35));
            color = 0xFF000000 | (r << 16) | (g << 8) | b;
        }

        // Glow only when hovered (still fixed size!)
        if (inHoveredConstellation) {
            int glowSize = isHoveredNode ? 5 : 3;
            int glowAlpha = isHoveredNode ? 0x70 : 0x35;
            for (int ring = glowSize; ring >= 2; ring--) {
                float t = 1.0f - (ring - 1) / (float)(glowSize - 1);
                int alpha = (int)(t * t * glowAlpha);
                int glowColor = (alpha << 24) | (color & 0x00FFFFFF);
                context.fill(x - ring, y - ring, x + ring + 1, y + ring + 1, glowColor);
            }
        }

        // Core: FIXED 2x2 or 1x1 pixel (never grows!)
        int coreSize = isHoveredNode ? 1 : 0;
        context.fill(x - coreSize, y - coreSize, x + coreSize + 1, y + coreSize + 1, color);
        
        // Tiny white center
        context.fill(x, y, x + 1, y + 1, node.status == Status.LOCKED ? 0x80FFFFFF : 0xFFFFFFFF);
    }

    private void drawBgStarfield(DrawContext context) {
        double parallaxX = panX * 0.04;
        double parallaxY = panY * 0.04;
        for (int i = 0; i < BG_STAR_COUNT; i++) {
            int alpha = bgStarBrightness[i];
            int col = (alpha << 24) | 0xFFFFFF;
            int x = (int) (bgStarX[i] + parallaxX) % width;
            int y = (int) (bgStarY[i] + parallaxY) % height;
            if (x < 0) x += width;
            if (y < 0) y += height;
            context.fill(x, y, x + 1, y + 1, col);
        }
    }

    private void drawShootingStars(DrawContext context) {
        long now = System.currentTimeMillis();
        for (int i = 0; i < SHOOTING_STAR_COUNT; i++) {
            long start = shootingStartMs[i];
            double elapsed = (now - start) / 1000.0;
            double duration = 2.0;
            if (elapsed < 0.0) continue;
            if (elapsed > duration) {
                Random rng = new Random(start + i * 7);
                shootingStartMs[i] = now + (long)(3000 + rng.nextDouble() * 12000);
                shootingAngle[i] = rng.nextDouble() * Math.PI * 2.0;
                shootingSpeed[i] = 200.0 + rng.nextDouble() * 250.0;
                shootingLength[i] = 40 + rng.nextInt(60);
                continue;
            }
            double progress = elapsed / duration;
            double cos = Math.cos(shootingAngle[i]);
            double sin = Math.sin(shootingAngle[i]);
            double startX = width * 0.5 + cos * width * 0.7;
            double startY = height * 0.3 + sin * height * 0.6;
            double headX = startX + cos * shootingSpeed[i] * elapsed;
            double headY = startY + sin * shootingSpeed[i] * elapsed;
            double tailX = headX - cos * shootingLength[i];
            double tailY = headY - sin * shootingLength[i];
            int alpha = (int) ((1.0 - progress) * 180);
            if (alpha <= 0) continue;
            int steps = shootingLength[i] / 2;
            for (int s = 0; s <= steps; s++) {
                double t = s / (double) steps;
                int x = (int) Math.round(tailX + t * (headX - tailX));
                int y = (int) Math.round(tailY + t * (headY - tailY));
                int a = (int) (alpha * t);
                int c = (a << 24) | shootingColor[i];
                if (x >= 0 && x < width && y >= 0 && y < height) {
                    context.fill(x, y, x + 1, y + 1, c);
                }
            }
        }
    }

    private static void drawDashedLine(DrawContext context, int x0, int y0, int x1, int y1, 
                                        int thickness, int color, int dashLen, int gapLen) {
        int dx = x1 - x0;
        int dy = y1 - y0;
        int dist = (int) Math.sqrt(dx * dx + dy * dy);
        if (dist == 0) return;
        
        double stepX = (double) dx / dist;
        double stepY = (double) dy / dist;
        
        int pattern = dashLen + gapLen;
        int segments = dist / pattern;
        
        for (int seg = 0; seg <= segments; seg++) {
            int startX = x0 + (int) (stepX * seg * pattern);
            int startY = y0 + (int) (stepY * seg * pattern);
            int endX = x0 + (int) (stepX * (seg * pattern + dashLen));
            int endY = y0 + (int) (stepY * (seg * pattern + dashLen));
            
            if (seg == segments) {
                endX = x1;
                endY = y1;
            }
            
            drawLineSegment(context, startX, startY, endX, endY, thickness, color);
        }
    }

    private static void drawLineSegment(DrawContext context, int x0, int y0, int x1, int y1, 
                                         int thickness, int color) {
        int dx = x1 - x0;
        int dy = y1 - y0;
        int steps = Math.max(Math.abs(dx), Math.abs(dy));
        if (steps == 0) return;
        int half = thickness / 2;
        for (int i = 0; i <= steps; i += 2) {
            int x = x0 + dx * i / steps;
            int y = y0 + dy * i / steps;
            context.fill(x - half, y - half, x + thickness - half, y + thickness - half, color);
        }
    }

    private void drawChrome(DrawContext context) {
        int completed = 0;
        for (Node n : nodes) if (n.status == Status.COMPLETED) completed++;

        context.fill(0, 0, width, 28, 0xC00B0C12);
        context.drawText(textRenderer, "СОЗВЕЗДИЯ", 12, 9, 0xFFD9B25F, true);
        String progress = completed + " / " + nodes.size();
        context.drawText(textRenderer, progress, width - textRenderer.getWidth(progress) - 12, 9, 0xFFE6E0D2, false);

        context.fill(0, height - 20, width, height, 0xC00B0C12);
        String hint = "Наведение — подсветить  •  Клик — подлететь  •  Колёсико — зум  •  Esc";
        context.drawCenteredTextWithShadow(textRenderer, hint, width / 2, height - 12, 0xFF606070);

        int ly = 36;
        drawLegendDot(context, 14, ly + 3, COMMON_WHITE);
        context.drawText(textRenderer, "Обычная", 22, ly, 0xFF606070, false);
        drawLegendDot(context, 86, ly + 3, RARE_BLUE);
        context.drawText(textRenderer, "Редкая", 94, ly, 0xFF606070, false);
        drawLegendDot(context, 150, ly + 3, EPIC_GOLD);
        context.drawText(textRenderer, "Эпическая", 158, ly, 0xFF606070, false);
        drawLegendDot(context, 234, ly + 3, MYTHIC_RED);
        context.drawText(textRenderer, "Мифическая", 242, ly, 0xFF606070, false);
    }

    private void drawLegendDot(DrawContext context, int x, int y, int color) {
        context.fill(x, y, x + 2, y + 2, color);
    }

    private void drawCustomTooltip(DrawContext context, Node node, int mouseX, int mouseY) {
        List<Text> lines = new ArrayList<>();
        String title = node.status == Status.LOCKED ? "???????" : node.title;
        lines.add(Text.literal(title).styled(s -> s.withColor(node.rarity.color).withBold(true)));
        String statusText = switch (node.status) {
            case COMPLETED -> "✓ Выполнено";
            case UNLOCKED -> "◆ Доступно";
            case LOCKED -> "▪ Закрыто";
        };
        lines.add(Text.literal(statusText).formatted(Formatting.GRAY));
        lines.add(Text.literal(node.hint).formatted(Formatting.GOLD));
        context.drawTooltip(textRenderer, lines, mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            dragging = true;
            movedWhileDragging = false;
            dragStartX = lastMouseX = mouseX;
            dragStartY = lastMouseY = mouseY;
            
            double cx = width * 0.5 + panX;
            double cy = height * 0.5 + panY;
            
            // Check if clicked on a star — "fly to" constellation
            for (Node node : nodes) {
                int nx = (int) Math.round(cx + node.x * zoom);
                int ny = (int) Math.round(cy + node.y * zoom);
                if (Math.hypot(mouseX - nx, mouseY - ny) <= 12) {
                    Constellation c = constellations.get(node.constellationIndex);
                    double zoomLevel = 2.8;
                    targetZoom = zoomLevel;
                    // Center the constellation
                    targetPanX = -c.centerX * zoomLevel;
                    targetPanY = -c.centerY * zoomLevel;
                    return true;
                }
            }
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) dragging = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (dragging && button == 0) {
            if (Math.hypot(mouseX - dragStartX, mouseY - dragStartY) > 4.0) movedWhileDragging = true;
            targetPanX += (mouseX - lastMouseX);
            targetPanY += (mouseY - lastMouseY);
            lastMouseX = mouseX;
            lastMouseY = mouseY;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (vertical != 0.0) {
            targetZoom = MathHelper.clamp(targetZoom + vertical * 0.12, 0.4, 3.0);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            if (zoom > 1.3) {
                // "Fly back" to center to see all 3 constellations
                targetZoom = 1.0;
                targetPanX = 0;
                targetPanY = 0;
            } else {
                close();
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
