import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Writes a slim copy of a jar: class files in the keep list copied, those in the stub list replaced by empty stubs (the
 * same name, version, access flags and superclass, nothing else: what the JVM verifier loads when it links a client
 * that names them), every other class file dropped, resources kept.
 *
 * <p>JDK 17+, no dependencies. Run: {@code java SlimJar.java <in.jar> <keep.txt> <stubs.txt|-> <out.jar>}; the lists
 * come from {@code JarSplit.java --keep-list --stub-list}. The same logic as a Gradle artifact transform applies the
 * slim jar to every classpath of a build (compile, tests, packaging).
 */
public class SlimJar {
    public static void main(String[] args) throws IOException {
        if (args.length != 4) {
            System.err.println("Usage: java SlimJar.java <in.jar> <keep.txt> <stubs.txt|-> <out.jar>");
            System.exit(2);
        }
        Set<String> keep = lines(Path.of(args[1]));
        Set<String> stubs = args[2].equals("-") ? Set.of() : lines(Path.of(args[2]));
        long kept = 0, stubbed = 0, dropped = 0, bytes = 0;
        try (ZipFile zip = new ZipFile(args[0]); OutputStream file = Files.newOutputStream(Path.of(args[3])); ZipOutputStream out = new ZipOutputStream(file)) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                if (e.isDirectory()) continue;
                boolean isClass = e.getName().endsWith(".class");
                byte[] data;
                if (isClass && stubs.contains(e.getName())) { data = stub(zip.getInputStream(e).readAllBytes()); stubbed++; }
                else if (!isClass || keep.contains(e.getName())) { data = zip.getInputStream(e).readAllBytes(); if (isClass) kept++; }
                else { dropped++; continue; }
                out.putNextEntry(new ZipEntry(e.getName()));
                out.write(data);
                out.closeEntry();
                bytes += data.length;
            }
        }
        System.out.printf(java.util.Locale.ROOT, "%s: %d classes kept, %d stubbed, %d dropped; %.1f MB extracted%n", args[3], kept, stubbed, dropped, bytes / 1e6);
    }

    static Set<String> lines(Path file) throws IOException {
        Set<String> out = new HashSet<>();
        for (String l : Files.readAllLines(file)) if (!l.isBlank()) out.add(l.trim());
        return out;
    }

    /** An empty class file with the original's version, access flags, name and superclass. */
    static byte[] stub(byte[] original) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(original));
        in.readInt();
        int minor = in.readUnsignedShort();
        int major = in.readUnsignedShort();
        int count = in.readUnsignedShort();
        String[] utf8 = new String[count];
        int[] classIndex = new int[count];
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> utf8[i] = in.readUTF();
                case 7 -> classIndex[i] = in.readUnsignedShort();
                case 8, 16, 19, 20 -> in.readUnsignedShort();
                case 3, 4, 9, 10, 11, 12, 17, 18 -> in.readInt();
                case 5, 6 -> { in.readLong(); i++; }
                case 15 -> { in.readUnsignedByte(); in.readUnsignedShort(); }
                default -> throw new IOException("Unknown constant pool tag " + tag);
            }
        }
        int access = in.readUnsignedShort();
        String thisName = utf8[classIndex[in.readUnsignedShort()]];
        int superIndex = in.readUnsignedShort();
        String superName = superIndex == 0 ? "java/lang/Object" : utf8[classIndex[superIndex]];
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0xCAFEBABE);
            out.writeShort(minor);
            out.writeShort(major);
            out.writeShort(5);
            out.writeByte(1); out.writeUTF(thisName);
            out.writeByte(7); out.writeShort(1);
            out.writeByte(1); out.writeUTF(superName);
            out.writeByte(7); out.writeShort(3);
            out.writeShort(access);
            out.writeShort(2);
            out.writeShort(4);
            for (int i = 0; i < 4; i++) out.writeShort(0);
        }
        return bytes.toByteArray();
    }
}
