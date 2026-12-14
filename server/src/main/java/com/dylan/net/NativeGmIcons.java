package com.dylan.net;

import com.dylan.pvf.GameScripts;
import com.dylan.pvf.script.ItemScript;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * 原生 GM 图标：直接读取客户端的 ImagePacks2/sprite_item*.NPK 并解码 Neople IMG，
 * 输出 PNG base64（与桌面端 /api/icon 协议一致）。不依赖 A4GmTool.Core。
 */
final class NativeGmIcons {
    static {
        // 不写磁盘缓存：服务端工作目录/临时目录可能无写权限，PNG 直接写内存流。
        ImageIO.setUseCache(false);
    }

    private static final int MAX_NPK_BYTES = 64 * 1024 * 1024;
    private static final int MAX_FRAMES = 100_000;
    private static final Pattern ICON_LINE = Pattern.compile("`([^`]+)`\\s*(\\d+)?");
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private final GameScripts scripts;
    private final GatewayData data;
    private final Map<String, NpkEntry> entries = new ConcurrentHashMap<>();
    private Path directory;
    private boolean indexed;

    private record NpkEntry(Path file, long offset, int length) {
    }

    private record IconRef(String path, int frame) {
    }

    NativeGmIcons(GameScripts scripts, GatewayData data) {
        this.scripts = scripts;
        this.data = data;
    }

    private synchronized void index() {
        if (indexed) {
            return;
        }
        indexed = true;
        directory = locateDirectory();
        if (directory == null) {
            return;
        }
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path p : stream) {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.startsWith("sprite_item") && name.endsWith(".npk")) {
                    files.add(p);
                }
            }
        } catch (IOException e) {
            return;
        }
        Collections.sort(files);
        for (Path file : files) {
            try {
                indexFile(file);
            } catch (IOException | RuntimeException ignored) {
                // 单个包损坏不影响其它包。
            }
        }
    }

    private static Path locateDirectory() {
        List<Path> candidates = new ArrayList<>();
        String property = System.getProperty("act4.imagepacks");
        if (property != null && !property.isBlank()) {
            candidates.add(Path.of(property));
        }
        candidates.add(Path.of("ImagePacks2"));
        candidates.add(Path.of("仙人60模拟客户端", "ImagePacks2"));
        candidates.add(Path.of("..", "仙人60模拟客户端", "ImagePacks2"));
        for (Path candidate : candidates) {
            if (!Files.isDirectory(candidate)) {
                continue;
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(candidate, "*.NPK")) {
                if (stream.iterator().hasNext()) {
                    return candidate.toAbsolutePath().normalize();
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    private void indexFile(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            if (size < 20 || size > MAX_NPK_BYTES) {
                return;
            }
            ByteBuffer header = ByteBuffer.allocate(20);
            readFully(channel, header, 0);
            byte[] h = header.array();
            if (!"NeoplePack_Bill".equals(new String(h, 0, 15, StandardCharsets.US_ASCII))) {
                return;
            }
            int count = leInt(h, 16);
            if (count < 1 || count > (size - 20) / 264) {
                return;
            }
            byte[] row = new byte[264];
            for (int i = 0; i < count; i++) {
                ByteBuffer bb = ByteBuffer.wrap(row);
                readFully(channel, bb, 20L + i * 264L);
                int start = leInt(row, 0);
                int length = leInt(row, 4);
                if (start < 20 || length < 32 || start > size - length) {
                    continue;
                }
                int n = 0;
                while (n < 256 && row[8 + n] != 0) {
                    n++;
                }
                String name = new String(row, 8, n, StandardCharsets.ISO_8859_1)
                        .replace('\\', '/');
                if (name.toLowerCase(Locale.ROOT).startsWith("sprite/")) {
                    name = name.substring(7);
                }
                if (!name.isEmpty()) {
                    entries.put(name.toLowerCase(Locale.ROOT),
                            new NpkEntry(file, start, length));
                }
            }
        }
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer, long position)
            throws IOException {
        long pos = position;
        while (buffer.hasRemaining()) {
            int n = channel.read(buffer, pos);
            if (n < 0) {
                throw new IOException("读取 NPK 越界");
            }
            pos += n;
        }
    }

    private static int leInt(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static byte[] readEntry(NpkEntry entry) throws IOException {
        try (FileChannel channel = FileChannel.open(entry.file(), StandardOpenOption.READ)) {
            ByteBuffer buffer = ByteBuffer.allocate(entry.length());
            readFully(channel, buffer, entry.offset());
            return buffer.array();
        }
    }

    // ---------------------------------------------------------------- 图标定位

    static Optional<IconRef> parseIcon(String scriptText) {
        if (scriptText == null) {
            return Optional.empty();
        }
        String lower = scriptText.toLowerCase(Locale.ROOT);
        int at = lower.indexOf("[icon]");
        if (at < 0) {
            return Optional.empty();
        }
        String tail = scriptText.substring(at + "[icon]".length());
        String[] lines = tail.split("\\R");
        for (int i = 0; i < lines.length && i < 8; i++) {
            String line = lines[i];
            if (i > 0 && line.trim().startsWith("[")) {
                break;
            }
            Matcher m = ICON_LINE.matcher(line);
            if (m.find()) {
                int frame = 0;
                if (m.group(2) != null) {
                    try {
                        frame = Integer.parseInt(m.group(2));
                    } catch (NumberFormatException ignored) {
                    }
                }
                return Optional.of(new IconRef(m.group(1), frame));
            }
        }
        return Optional.empty();
    }

    private Optional<byte[]> render(IconRef ref) {
        if (ref == null || ref.path() == null || ref.path().isBlank()) {
            return Optional.empty();
        }
        index();
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        String key = ref.path().replace('\\', '/').replaceFirst("^/+", "");
        if (key.toLowerCase(Locale.ROOT).startsWith("sprite/")) {
            key = key.substring(7);
        }
        NpkEntry entry = entries.get(key.toLowerCase(Locale.ROOT));
        if (entry == null) {
            return Optional.empty();
        }
        String cacheKey = key + "#" + ref.frame();
        String cached = CACHE.get(cacheKey);
        if (cached != null) {
            return Optional.of(Base64.getDecoder().decode(cached));
        }
        try {
            byte[] img = readEntry(entry);
            Optional<byte[]> png = decodeImg(img, ref.frame());
            if (png.isPresent()) {
                if (CACHE.size() > 3000) {
                    CACHE.clear();
                }
                CACHE.put(cacheKey, Base64.getEncoder().encodeToString(png.get()));
            }
            return png;
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    // ---------------------------------------------------------------- IMG 解码

    private static Optional<byte[]> decodeImg(byte[] data, int frame) {
        if (data.length < 32 || frame < 0) {
            return Optional.empty();
        }
        if (!"Neople Image File".equals(new String(data, 0, 17, StandardCharsets.US_ASCII))) {
            return Optional.empty();
        }
        if (leInt(data, 24) != 1) {
            return Optional.empty();
        }
        int count = leInt(data, 28);
        if (frame >= count || count > MAX_FRAMES) {
            return Optional.empty();
        }
        int pos = 32;
        int target = frame;
        int links = 0;
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i <= target; i++) {
            offsets.add(pos);
            if (pos + 4 > data.length) {
                return Optional.empty();
            }
            int fmt = leInt(data, pos);
            pos += 4;
            if (fmt == 17) {
                if (pos + 4 > data.length) {
                    return Optional.empty();
                }
                int link = leInt(data, pos);
                pos += 4;
                if (i == target) {
                    if (link < 0 || link >= i || ++links > 16) {
                        return Optional.empty();
                    }
                    target = link;
                    i = link - 1;
                    pos = offsets.get(link);
                }
                continue;
            }
            if (pos + 16 > data.length) {
                return Optional.empty();
            }
            int enc = leInt(data, pos);
            int w = leInt(data, pos + 4);
            int h = leInt(data, pos + 8);
            int len = leInt(data, pos + 12);
            // enc/w/h/len 之后还有 16 字节保留区，数据从帧起点 +36 开始。
            pos += 32;
            if (w <= 0 || w > 1024 || h <= 0 || h > 1024 || fmt < 14 || fmt > 16) {
                return Optional.empty();
            }
            int size = w * h * (fmt == 16 ? 4 : 2);
            if (enc == 5) {
                len = size;
            }
            if (len < 1 || len > data.length - pos) {
                return Optional.empty();
            }
            if (i != target) {
                pos += len;
                continue;
            }
            byte[] src = new byte[size];
            if (enc == 5) {
                System.arraycopy(data, pos, src, 0, size);
            } else if (enc == 6 && len > 6) {
                try (InflaterInputStream in = new InflaterInputStream(
                        new ByteArrayInputStream(data, pos + 2, len - 2), new Inflater(true))) {
                    int filled = 0;
                    while (filled < size) {
                        int n = in.read(src, filled, size - filled);
                        if (n <= 0) {
                            return Optional.empty();
                        }
                        filled += n;
                    }
                } catch (IOException e) {
                    return Optional.empty();
                }
            } else {
                return Optional.empty();
            }
            byte[] bgra = new byte[4 * w * h];
            if (fmt == 16) {
                System.arraycopy(src, 0, bgra, 0, Math.min(src.length, bgra.length));
            } else {
                for (int j = 0; j < w * h; j++) {
                    int u = (src[j * 2] & 0xFF) | ((src[j * 2 + 1] & 0xFF) << 8);
                    for (int c = 0; c < 3; c++) {
                        bgra[j * 4 + c] = (byte) (fmt == 14
                                ? ((u >> (c * 4)) & 15) * 17
                                : ((u >> (c * 5)) & 31) * 255 / 31);
                    }
                    bgra[j * 4 + 3] = (byte) (fmt == 14
                            ? ((u >> 12) & 15) * 17
                            : (u >> 15) * 255);
                }
            }
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            int[] pixels = new int[w * h];
            for (int j = 0; j < pixels.length; j++) {
                int b = bgra[j * 4] & 0xFF;
                int g = bgra[j * 4 + 1] & 0xFF;
                int r = bgra[j * 4 + 2] & 0xFF;
                int a = bgra[j * 4 + 3] & 0xFF;
                pixels[j] = (a << 24) | (r << 16) | (g << 8) | b;
            }
            image.setRGB(0, 0, w, h, pixels, 0, w);
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                ImageIO.write(image, "png", out);
                return Optional.of(out.toByteArray());
            } catch (IOException e) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    // ---------------------------------------------------------------- 接口

    Object itemIcon(com.google.gson.JsonObject b) throws SQLException {
        int id = NativeGmApi.number(b, "id", Integer.MAX_VALUE);
        Map<String, Object> out = new LinkedHashMap<>();
        if (scripts == null) {
            out.put("ok", false);
            out.put("png", "");
            out.put("error", "PVF 未读取");
            return out;
        }
        Optional<ItemScript> item = scripts.item(id);
        if (item.isEmpty()) {
            out.put("ok", false);
            out.put("png", "");
            out.put("error", "物品不存在");
            return out;
        }
        Optional<IconRef> ref = Optional.empty();
        Optional<String> text = scripts.itemScriptText(id);
        if (text.isPresent()) {
            ref = parseIcon(text.get());
        }
        Optional<byte[]> png = ref.flatMap(this::render);
        out.put("ok", png.isPresent());
        out.put("png", png.map(bytes -> Base64.getEncoder().encodeToString(bytes)).orElse(""));
        if (png.isEmpty()) {
            out.put("error", "图标未找到");
        }
        return out;
    }

    Object skillIcon(com.google.gson.JsonObject b) throws SQLException {
        int characNo = NativeGmApi.number(b, "characNo", Integer.MAX_VALUE);
        int skillIndex = NativeGmApi.number(b, "skillIndex", 65535);
        Map<String, Object> out = new LinkedHashMap<>();
        int job = -1;
        try (Connection c = data.open(); PreparedStatement ps = c.prepareStatement(
                "SELECT job FROM charac_info WHERE charac_no = ? AND delete_flag = 0")) {
            ps.setInt(1, characNo);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    job = rs.getInt(1);
                }
            }
        }
        if (job < 0 || scripts == null) {
            out.put("ok", false);
            out.put("png", "");
            out.put("error", "角色或 PVF 不可用");
            return out;
        }
        Optional<IconRef> ref = scripts.skillScriptText(job, skillIndex).flatMap(NativeGmIcons::parseIcon);
        Optional<byte[]> png = ref.flatMap(this::render);
        out.put("ok", png.isPresent());
        out.put("png", png.map(bytes -> Base64.getEncoder().encodeToString(bytes)).orElse(""));
        if (png.isEmpty()) {
            out.put("error", "技能图标未找到");
        }
        return out;
    }
}
