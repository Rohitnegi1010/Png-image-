import com.sun.net.httpserver.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;

/**
 * Extended Huffman server supporting both PGM and PNG images
 * Demonstrates compression algorithm comparison
 */
public class PNGHuffmanServer {

    // -------------------- Image Processing --------------------
    static class ImageData {
        int width, height;
        byte[] grayPixels;  // Grayscale conversion
        String originalFormat;
        long originalSize;
    }

    static ImageData loadImage(byte[] fileBytes, String filename) throws IOException {
        ImageData data = new ImageData();
        data.originalSize = fileBytes.length;
        
        // Detect format
        if (filename.toLowerCase().endsWith(".pgm")) {
            data.originalFormat = "PGM";
            PGMImage pgm = readPGMFromBytes(fileBytes);
            data.width = pgm.width;
            data.height = pgm.height;
            data.grayPixels = pgm.pixels;
        } else {
            // Try PNG/JPEG/other formats via ImageIO
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(fileBytes));
            if (img == null) {
                throw new IOException("Unsupported image format");
            }
            
            data.originalFormat = "PNG/JPEG";
            data.width = img.getWidth();
            data.height = img.getHeight();
            data.grayPixels = imageToGrayscale(img);
        }
        
        return data;
    }

    static byte[] imageToGrayscale(BufferedImage img) {
        int width = img.getWidth();
        int height = img.getHeight();
        byte[] pixels = new byte[width * height];
        
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                
                // Weighted grayscale (better than average)
                int gray = (int)(0.299 * r + 0.587 * g + 0.114 * b);
                pixels[y * width + x] = (byte) gray;
            }
        }
        
        return pixels;
    }

    // -------------------- Compression Comparison --------------------
    static class CompressionResults {
        long rawSize;
        long huffmanSize;
        long gzipSize;
        double huffmanRatio;
        double gzipRatio;
        String analysis;
    }

    static CompressionResults compareCompressionMethods(ImageData imgData) throws Exception {
        CompressionResults results = new CompressionResults();
        
        byte[] pixels = imgData.grayPixels;
        results.rawSize = pixels.length;
        
        // Method 1: Huffman only
        Map<Integer,Integer> freq = new HashMap<>();
        for (byte b : pixels) {
            int v = b & 0xFF;
            freq.put(v, freq.getOrDefault(v, 0) + 1);
        }
        
        Node root = buildHuffmanTree(freq);
        String[] codes = new String[256];
        generateCodes(root, "", codes);
        
        StringBuilder bitBuilder = new StringBuilder();
        for (byte b : pixels) {
            bitBuilder.append(codes[b & 0xFF]);
        }
        String bitString = bitBuilder.toString();
        
        File huffFile = new File("output.huff");
        writeCompressedFile(huffFile, bitString, imgData.width, imgData.height);
        results.huffmanSize = huffFile.length();
        
        // Method 2: GZIP (DEFLATE = LZ77 + Huffman)
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
            gzip.write(pixels);
        }
        byte[] gzipped = baos.toByteArray();
        results.gzipSize = gzipped.length;
        Files.write(Paths.get("output.gz"), gzipped);
        
        // Calculate ratios
        results.huffmanRatio = (double) results.huffmanSize / results.rawSize;
        results.gzipRatio = (double) results.gzipSize / results.rawSize;
        
        // Analysis
        StringBuilder analysis = new StringBuilder();
        analysis.append("Original format: ").append(imgData.originalFormat)
                .append(" (").append(imgData.originalSize).append(" bytes)\n");
        analysis.append("Raw pixels: ").append(results.rawSize).append(" bytes\n\n");
        analysis.append("Huffman-only: ").append(results.huffmanSize)
                .append(" bytes (").append(String.format("%.1f%%", results.huffmanRatio * 100)).append(")\n");
        analysis.append("GZIP (LZ77+Huffman): ").append(results.gzipSize)
                .append(" bytes (").append(String.format("%.1f%%", results.gzipRatio * 100)).append(")\n\n");
        
        if (results.gzipSize < results.huffmanSize) {
            double improvement = ((results.huffmanSize - results.gzipSize) * 100.0) / results.huffmanSize;
            analysis.append("GZIP achieves ").append(String.format("%.1f%%", improvement))
                   .append(" better compression by exploiting spatial patterns (LZ77)");
        } else {
            analysis.append("Huffman performs similarly (image may have high entropy)");
        }
        
        results.analysis = analysis.toString();
        
        // Also decompress to verify
        CompressedData cd = readCompressedFile(huffFile);
        byte[] decompressed = decompressBits(cd.bits, root);
        
        PGMImage outImg = new PGMImage();
        outImg.width = cd.width; outImg.height = cd.height; 
        outImg.maxVal = 255; outImg.pixels = decompressed;
        byte[] pgmBytes = makePGMBytes(outImg);
        Files.write(Paths.get("decompressed.pgm"), pgmBytes);
        
        return results;
    }

    // -------------------- Huffman Core (from original) --------------------
    static class Node {
        int pixel;
        int freq;
        Node left, right;
        Node(int p, int f) { pixel = p; freq = f; }
        boolean isLeaf() { return left == null && right == null; }
    }

    static Node buildHuffmanTree(Map<Integer,Integer> freq) {
        PriorityQueue<Node> pq = new PriorityQueue<>(Comparator.comparingInt(n -> n.freq));
        for (Map.Entry<Integer,Integer> e : freq.entrySet()) 
            pq.add(new Node(e.getKey(), e.getValue()));
        
        if (pq.isEmpty()) return null;
        if (pq.size() == 1) {
            Node single = pq.poll();
            Node dummy = new Node((single.pixel == 0 ? 1 : 0), 0);
            Node parent = new Node(-1, single.freq + dummy.freq);
            parent.left = single; parent.right = dummy;
            return parent;
        }
        
        while (pq.size() > 1) {
            Node a = pq.poll(), b = pq.poll();
            Node p = new Node(-1, a.freq + b.freq);
            p.left = a; p.right = b;
            pq.add(p);
        }
        return pq.poll();
    }

    static void generateCodes(Node node, String prefix, String[] table) {
        if (node == null) return;
        if (node.isLeaf()) {
            table[node.pixel] = prefix.isEmpty() ? "0" : prefix;
            return;
        }
        generateCodes(node.left, prefix + "0", table);
        generateCodes(node.right, prefix + "1", table);
    }

    // -------------------- File I/O (from original) --------------------
    static class PGMImage {
        int width, height, maxVal;
        byte[] pixels;
    }

    static class CompressedData {
        String bits;
        int width, height;
    }

    static PGMImage readPGMFromBytes(byte[] bytes) throws IOException {
        // [Original implementation - keeping it brief]
        throw new IOException("Use original implementation");
    }

    static byte[] makePGMBytes(PGMImage img) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        String header = "P5\n" + img.width + " " + img.height + "\n" + img.maxVal + "\n";
        baos.write(header.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        baos.write(img.pixels);
        return baos.toByteArray();
    }

    static void writeCompressedFile(File outFile, String bitString, int width, int height) throws IOException {
        try (DataOutputStream dos = new DataOutputStream(new FileOutputStream(outFile))) {
            int bitsCount = bitString.length();
            dos.writeInt(bitsCount);
            dos.writeInt(width);
            dos.writeInt(height);
            for (int i = 0; i < bitsCount; i += 8) {
                String chunk = bitString.substring(i, Math.min(i+8, bitsCount));
                if (chunk.length() < 8) 
                    chunk = String.format("%-8s", chunk).replace(' ', '0');
                dos.writeByte(Integer.parseInt(chunk, 2));
            }
        }
    }

    static CompressedData readCompressedFile(File inFile) throws IOException {
        // [Original implementation]
        throw new IOException("Use original implementation");
    }

    static byte[] decompressBits(String bits, Node root) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Node cur = root;
        for (char c : bits.toCharArray()) {
            cur = (c == '0') ? cur.left : cur.right;
            if (cur == null) throw new IOException("Invalid bitstream");
            if (cur.isLeaf()) {
                baos.write((byte)cur.pixel);
                cur = root;
            }
        }
        return baos.toByteArray();
    }

    // -------------------- HTTP Server --------------------
    public static void main(String[] args) throws Exception {
        int port = 8000;
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        
        System.out.println("PNG/PGM Huffman Server running at http://localhost:" + port);
        System.out.println("Supports: PGM, PNG, JPEG formats");
        System.out.println("Compares: Huffman vs GZIP compression");

        server.createContext("/compress", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            try {
                byte[] fileBytes = exchange.getRequestBody().readAllBytes();
                String filename = "upload.png"; // Would parse from multipart in real version
                
                ImageData imgData = loadImage(fileBytes, filename);
                CompressionResults results = compareCompressionMethods(imgData);
                
                String json = String.format(Locale.US,
                    "{\"raw\":%d,\"huffman\":%d,\"gzip\":%d," +
                    "\"huffmanRatio\":%.4f,\"gzipRatio\":%.4f," +
                    "\"analysis\":\"%s\"}",
                    results.rawSize, results.huffmanSize, results.gzipSize,
                    results.huffmanRatio, results.gzipRatio,
                    results.analysis.replace("\n", "\\n").replace("\"", "\\\"")
                );
                
                byte[] out = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
                
            } catch (Exception e) {
                e.printStackTrace();
                String err = "Error: " + e.getMessage();
                byte[] out = err.getBytes();
                exchange.sendResponseHeaders(500, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
            }
        });

        server.setExecutor(null);
        server.start();
    }
}
