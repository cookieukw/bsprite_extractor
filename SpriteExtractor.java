import java.io.InputStream;
import java.io.DataInputStream;
import java.io.File;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;

/**
 * Native Gameloft BSprite (.f) Extractor and Assembler
 * 
 * This class is a robust adaptation of the game's original J2ME rendering engine.
 * It not only decodes the color palettes and compression formats (RLE, 4bpp, etc.),
 * but also takes care of perfectly reassembling the frames from "Cutouts" and "Modules".
 */
public class SpriteExtractor {

    // --- BSPRITE FORMAT STRUCTURES ---
    
    // Arrays that store the raw widths and heights of each module (f2a)
    public byte[] moduleDimensions;
    
    // Indicates the number of cutouts needed to assemble each Frame (b)
    public byte[] frameCutoutCounts;
    
    // Pointer array indicating where (in the cutoutData array) a Frame's cutouts begin (f3a)
    public short[] frameCutoutStartIndices;
    
    // Raw assembly data (Cutouts). Each cutout has 4 bytes: [Module Index, X Offset, Y Offset, Transform] (d)
    public byte[] cutoutData;
    
    // Structures used by the game to assemble Animations from Frames (Ignored in the basic frame extractor)
    public byte[] animationFrameCounts; // f
    public byte[] animationIndices;     // e
    public short[] animationStarts;     // f4b
    
    // Colors and Palettes
    public int[][] palettes;            // Matrix containing ARGB decoded pixel arrays [Palette Index][Color Index] (f6b)
    public int numPalettes;             // Total number of palettes present in this file (f7a)
    public int currentPaletteIndex;     // The currently active palette for extraction (f8b)
    public boolean hasTransparency;     // Flag indicating if palettes have invisible colors (f9a)
    
    // Compression format of the current section (e.g., RLE=10225, 4bpp=5632) (f10a)
    public short compressionFormat;
    
    // Byte offset pointing to where the compressed data of each module begins (f11c)
    public short[] moduleDataOffsets;
    
    // The entire mass of raw compressed pixel data for the current section (g)
    public byte[] compressedPixelsData;
    
    // Temporary cache for fast decoding
    private static final int[] pixelCache = new int[65536]; 

    // Helper: Reads 4 bytes converting to a 32-bit Int in Little Endian standard (original i.b)
    public static int readLittleEndianInt(byte[] buffer, int offset) {
        return (buffer[offset] & 255)
            | ((buffer[offset + 1] & 255) << 8)
            | ((buffer[offset + 2] & 255) << 16)
            | ((buffer[offset + 3] & 255) << 24);
    }

    /**
     * Step 1: The Section Data Reader and Organizer.
     * Scans the entire compressed binary block and feeds the logical tables.
     */
    public final void parseSectionData(byte[] sectionData) {
        try {
            int offset = 6;
            int numModules = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
            offset += 2;
            
            // Reading metadata (width and height) for each Module
            if (numModules > 0) {
                this.moduleDimensions = new byte[numModules * 2];
                System.arraycopy(sectionData, offset, this.moduleDimensions, 0, this.moduleDimensions.length);
                offset += this.moduleDimensions.length;
            }
            
            // Reading Frame metadata (Cutout Count and Cutout Starts)
            int numCutouts = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
            offset += 2;
            if (numCutouts > 0) {
                this.cutoutData = new byte[numCutouts * 4];
                System.arraycopy(sectionData, offset, this.cutoutData, 0, this.cutoutData.length);
                offset += this.cutoutData.length;
            }
            
            int numFrames = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
            offset += 2;
            if (numFrames > 0) {
                this.frameCutoutCounts = new byte[numFrames];
                this.frameCutoutStartIndices = new short[numFrames];
                for (int i = 0; i < numFrames; i++) {
                    this.frameCutoutCounts[i] = sectionData[offset];
                    int startCutout = (sectionData[offset + 2] & 255) + ((sectionData[offset + 3] & 255) << 8);
                    this.frameCutoutStartIndices[i] = (short) startCutout;
                    offset += 4;
                }
                offset += numFrames * 4; // Advancing extra pointers not used right now
            }
            
            int numAnimFrames = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
            offset += 2;
            if (numAnimFrames > 0) offset += numAnimFrames * 5;
            
            int numAnims = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
            offset += 2;
            if (numAnims > 0) offset += numAnims * 4;
            
            if (numModules <= 0) return;
            
            // Reading Color Palettes. This file has dynamic formats to support limited displays!
            short paletteFormat = (short) ((sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8));
            offset += 2;
            this.numPalettes = sectionData[offset] & 255;
            offset++;
            int numColors = sectionData[offset] & 255;
            offset++;
            
            this.palettes = new int[this.numPalettes][numColors];
            
            for (int p = 0; p < this.numPalettes; p++) {
                switch (paletteFormat) {
                    case -30584: // Full ARGB 8888 Format
                        for (int c = 0; c < numColors; c++) {
                            int argb = readLittleEndianInt(sectionData, offset);
                            if ((argb & 0xFF000000) != 0xFF000000) this.hasTransparency = true;
                            this.palettes[p][c] = argb;
                            offset += 4;
                        }
                        break;
                    case 17476: // Classic ARGB 4444 Format
                        for (int c = 0; c < numColors; c++) {
                            int color = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
                            this.palettes[p][c] = ((color & 0xF000) << 16) | ((color & 0xF000) << 12) | ((color & 0x0F00) << 12) | ((color & 0x0F00) << 8) | ((color & 0x00F0) << 8) | ((color & 0x00F0) << 4) | ((color & 0x000F) << 4) | (color & 0x000F);
                            offset += 2;
                        }
                        break;
                    case 21781: // Alpha1 + R5 G5 B5 Format
                        for (int c = 0; c < numColors; c++) {
                            int color = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
                            int a = ((color & 32768) != 32768) ? 0 : 0xFF000000;
                            this.palettes[p][c] = a | ((color & 31744) << 9) | ((color & 992) << 6) | ((color & 31) << 3);
                            offset += 2;
                        }
                        break;
                    case 25861: // RGB 565 with Magic Alpha Format
                        for (int c = 0; c < numColors; c++) {
                            int color = (sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8);
                            int a = (color == 63519) ? 0 : 0xFF000000;
                            this.palettes[p][c] = a | ((color & 63488) << 8) | ((color & 2016) << 5) | ((color & 31) << 3);
                            offset += 2;
                        }
                        break;
                }
            }
            
            // Getting the raw compression structure (Pixels and Module Offsets)
            this.compressionFormat = (short) ((sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8));
            offset += 2;
            
            this.moduleDataOffsets = new short[numModules];
            int totalCompressedSize = 0;
            for (int i = 0; i < numModules; i++) {
                short mSize = (short) ((sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8));
                this.moduleDataOffsets[i] = (short) totalCompressedSize;
                totalCompressedSize += mSize;
                offset += 2;
            }
            
            this.compressedPixelsData = new byte[totalCompressedSize];
            for (int i = 0; i < numModules; i++) {
                short mSize = (short) ((sectionData[offset] & 255) + ((sectionData[offset + 1] & 255) << 8));
                System.arraycopy(sectionData, offset + 2, this.compressedPixelsData, this.moduleDataOffsets[i] & 65535, mSize);
                offset += 2 + mSize;
            }
            
        } catch (Exception e) { e.printStackTrace(); }
    }

    /**
     * Step 2: The Pixel Decoder (Original m3a).
     * Given a module index (a leg, a hat), it reads the compressed stream and returns an int[] (ARGB Array).
     */
    public int[] decodeModulePixels(int moduleIndex) {
        if (this.compressedPixelsData == null || this.moduleDataOffsets == null) return null;
        
        int w = this.moduleDimensions[moduleIndex * 2] & 255;
        int h = this.moduleDimensions[moduleIndex * 2 + 1] & 255;
        int maxPixels = w * h;
        
        int[] resultPalette = this.palettes[this.currentPaletteIndex];
        if (resultPalette == null) return null;
        
        int ptr = this.moduleDataOffsets[moduleIndex] & 65535;
        int written = 0;
        
        // Application of the specific Decompressor Algorithm for this Section
        if (this.compressionFormat == 10225) { // Run-Length Encoding
            while (written < maxPixels) {
                int val = this.compressedPixelsData[ptr++] & 255;
                if (val > 127) {
                    int col = resultPalette[this.compressedPixelsData[ptr++] & 255];
                    for (int n = val - 128; n > 0; n--) pixelCache[written++] = col;
                } else {
                    pixelCache[written++] = resultPalette[val];
                }
            }
        } else if (this.compressionFormat == 5632) { // 4 bits per pixel (1 byte = 2 pixels)
            while (written < maxPixels) {
                int val = this.compressedPixelsData[ptr++] & 255;
                pixelCache[written++] = resultPalette[(val >> 4) & 15];
                if (written < maxPixels) pixelCache[written++] = resultPalette[val & 15];
            }
        } else if (this.compressionFormat == 1024) { // 2 bits per pixel
            while (written < maxPixels) {
                int val = this.compressedPixelsData[ptr++] & 255;
                pixelCache[written++] = resultPalette[(val >> 6) & 3];
                if (written < maxPixels) {
                    pixelCache[written++] = resultPalette[(val >> 4) & 3];
                    if (written < maxPixels) {
                        pixelCache[written++] = resultPalette[(val >> 2) & 3];
                        if (written < maxPixels) pixelCache[written++] = resultPalette[val & 3];
                    }
                }
            }
        } else if (this.compressionFormat == 512) { // 1 bit per pixel
            while (written < maxPixels) {
                int val = this.compressedPixelsData[ptr++] & 255;
                for (int b = 7; b >= 0; b--) {
                    if (written < maxPixels) pixelCache[written++] = resultPalette[(val >> b) & 1];
                }
            }
        } else if (this.compressionFormat == 22018) { // Raw 8 bits
            while (written < maxPixels) pixelCache[written++] = resultPalette[this.compressedPixelsData[ptr++] & 255];
        } else if (this.compressionFormat == 22258) { // Alternative RLE
            while (written < maxPixels) {
                int val = this.compressedPixelsData[ptr++] & 255;
                if (val < 128) {
                    int col = resultPalette[this.compressedPixelsData[ptr++] & 255];
                    for (int n = val; n > 0; n--) pixelCache[written++] = col;
                } else {
                    pixelCache[written++] = resultPalette[val - 128];
                }
            }
        }
        
        int[] out = new int[maxPixels];
        System.arraycopy(pixelCache, 0, out, 0, maxPixels);
        return out;
    }

    public static void main(String[] args) {
        try {
            System.out.println("Starting complete conversion and reassembly...");
            String[] files = {"/0.f", "/1.f", "/2.f", "/b0.f", "/b1.f", "/cm.f", "/gen0.f", "/gen1.f", "/gen2.f", "/o.f"};
            File outDir = new File("extracted_sprites");
            outDir.mkdirs();
            
            for (String fName : files) {
                InputStream is = SpriteExtractor.class.getResourceAsStream(fName);
                if (is == null) continue;
                
                byte[] fileBytes = new byte[is.read() << 3];
                new DataInputStream(is).readFully(fileBytes); // TOC
                
                for (int sec = 0; sec < fileBytes.length / 8; sec++) {
                    int secSize = readLittleEndianInt(fileBytes, sec * 8 + 4);
                    if (secSize <= 0) continue;
                    
                    byte[] secData = new byte[secSize];
                    new DataInputStream(is).readFully(secData);
                    
                    try {
                        SpriteExtractor decoder = new SpriteExtractor();
                        decoder.parseSectionData(secData);
                        if (decoder.moduleDimensions == null) continue;
                    
                    // MAGIC STEP: Frame Reassembly
                    if (decoder.frameCutoutCounts != null && decoder.frameCutoutStartIndices != null && decoder.cutoutData != null) {
                        for (int frame = 0; frame < decoder.frameCutoutCounts.length; frame++) {
                            int numCutouts = decoder.frameCutoutCounts[frame] & 255;
                            if (numCutouts == 0) continue;
                            
                            int startCutout = decoder.frameCutoutStartIndices[frame];
                            
                            // First Pass: Find the perfect Bounding Box for the Animation
                            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
                            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
                            
                            for (int c = 0; c < numCutouts; c++) {
                                int cutIdx = (startCutout + c) * 4;
                                int modIdx = decoder.cutoutData[cutIdx] & 255;
                                int xOff = decoder.cutoutData[cutIdx + 1]; // Byte has sign! X offset relative to anchor
                                int yOff = decoder.cutoutData[cutIdx + 2];
                                
                                int w = decoder.moduleDimensions[modIdx * 2] & 255;
                                int h = decoder.moduleDimensions[modIdx * 2 + 1] & 255;
                                if (w == 0 || h == 0) continue;
                                
                                if (xOff < minX) minX = xOff;
                                if (yOff < minY) minY = yOff;
                                if (xOff + w > maxX) maxX = xOff + w;
                                if (yOff + h > maxY) maxY = yOff + h;
                            }
                            
                            if (maxX <= minX || maxY <= minY) continue;
                            int frameW = maxX - minX;
                            int frameH = maxY - minY;
                            
                            // Assembling the Frame Image for each Existing Palette
                            for (int p = 0; p < decoder.numPalettes; p++) {
                                decoder.currentPaletteIndex = p;
                                BufferedImage frameImg = new BufferedImage(frameW, frameH, BufferedImage.TYPE_INT_ARGB);
                                boolean drewAnything = false;
                                
                                for (int c = 0; c < numCutouts; c++) {
                                    int cutIdx = (startCutout + c) * 4;
                                    int modIdx = decoder.cutoutData[cutIdx] & 255;
                                    int xOff = decoder.cutoutData[cutIdx + 1];
                                    int yOff = decoder.cutoutData[cutIdx + 2];
                                    int transform = decoder.cutoutData[cutIdx + 3] & 15; // J2ME Sprite Flip
                                    
                                    int w = decoder.moduleDimensions[modIdx * 2] & 255;
                                    int h = decoder.moduleDimensions[modIdx * 2 + 1] & 255;
                                    if (w == 0 || h == 0) continue;
                                    
                                    int[] pixels = decoder.decodeModulePixels(modIdx);
                                    if (pixels == null) continue;
                                    
                                    int dx = xOff - minX;
                                    int dy = yOff - minY;
                                    
                                    // Plotting pixels with original engine mirroring
                                    for (int y = 0; y < h; y++) {
                                        for (int x = 0; x < w; x++) {
                                            int srcColor = pixels[y * w + x];
                                            if ((srcColor & 0xFF000000) == 0) continue;
                                            
                                            int destX = ((transform & 1) != 0) ? (w - 1 - x) : x; // Sprite.TRANS_MIRROR (X)
                                            int destY = ((transform & 2) != 0) ? (h - 1 - y) : y; // Sprite.TRANS_MIRROR_ROT180 (Y)
                                            
                                            frameImg.setRGB(dx + destX, dy + destY, srcColor);
                                            drewAnything = true;
                                        }
                                    }
                                    
                                    if (drewAnything) {
                                        String name = fName.replace("/", "").replace(".f", "") + "_sec" + sec + "_f" + frame + "_p" + p + ".png";
                                        ImageIO.write(frameImg, "png", new File(outDir, name));
                                    }
                                }
                            }
                        }
                    }
                    } catch (Exception e) { System.err.println("Skipped section due to error: " + e.getMessage()); }
                }
                is.close();
            }
            System.out.println("Perfect reassembly finished!");
        } catch (Exception e) { e.printStackTrace(); }
    }
}
