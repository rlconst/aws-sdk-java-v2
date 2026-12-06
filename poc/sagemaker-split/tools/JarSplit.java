import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Proposes splitting a generated AWS SDK service jar into a core jar, an async jar and one jar per family of
 * operations, classes kept in their packages; sizes everything in extracted bytes (what an AWS Lambda limit counts).
 *
 * <p>JDK 17+, no dependencies. Run: {@code java JarSplit.java <service.jar> [--uses Op1,Op2] [--lists <dir>]
 * [--keep-list <file>] [--stub-list <file>]}.
 *
 * <ul>
 *   <li>An operation is a {@code XRequest} class with its {@code XResponse} (base requests others extend aside).
 *   <li>Its closure: its request, response, marshaller and paginators, and every class they name, transitively; the
 *       service's root-package classes (the clients name every operation) are not entered.
 *   <li>Operations group by resource (the name without its verb, made singular), resources into families by their
 *       first word. A family's jar holds the classes only its operations reach. A family reaching more shared bytes
 *       than its own (a search) depends on the owning families' jars instead of making their shapes shared.
 *   <li>The async client and its paginators' publishers form a jar of their own; the core keeps the rest.
 *   <li>{@code --uses}: what one application calling those operations needs, and the lower bound.
 *   <li>{@code --keep-list}: the classes to keep when slimming the jar for {@code --uses} in one's own build (level A:
 *       every class the synchronous client names stays, so the JVM verifier can link it). With {@code --stub-list},
 *       level B: the unused operations' request, response, marshaller and iterable classes listed apart, to be replaced
 *       by empty stubs of the same name and superclass.
 * </ul>
 */
public class JarSplit {
    record Entry(String name, long size, Set<String> refs, Set<String> supers) {}

    static final Pattern TYPE = Pattern.compile("L([\\w/$]+);");

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: java JarSplit.java <jar> [--uses A,B] [--lists dir] [--keep-list file] [--stub-list file]");
            System.exit(2);
        }
        Path jarPath = Path.of(args[0]);
        Set<String> uses = new TreeSet<>();
        Path lists = null, keepList = null, stubList = null;
        for (int i = 1; i < args.length; i += 2) {
            switch (args[i]) {
                case "--uses" -> Arrays.stream(args[i + 1].split(",")).map(String::trim).filter(s -> !s.isEmpty())
                        .map(s -> Character.toUpperCase(s.charAt(0)) + s.substring(1)).forEach(uses::add);
                case "--lists" -> lists = Path.of(args[i + 1]);
                case "--keep-list" -> keepList = Path.of(args[i + 1]);
                case "--stub-list" -> stubList = Path.of(args[i + 1]);
                default -> throw new IllegalArgumentException("Unknown option " + args[i]);
            }
        }
        Map<String, Entry> jar = read(jarPath);
        String root = jar.keySet().stream()
                .filter(k -> k.endsWith("Client") && !simple(k).startsWith("Default") && !simple(k).contains("Async"))
                .min(Comparator.comparingInt(String::length)).map(k -> k.substring(0, k.lastIndexOf('/')))
                .orElseThrow(() -> new IllegalStateException("No *Client class in " + jarPath));
        Split split = split(jar, root);
        System.out.print(report(split, jarPath.getFileName().toString(), uses));
        if (lists != null) writeLists(split, lists);
        if (keepList != null) {
            Set<String> levelA = keepList(jar, root, uses);
            Set<String> stubs = stubList == null ? Set.of() : stubs(jar, levelA, uses);
            Set<String> keep = new TreeSet<>(levelA);
            keep.removeAll(stubs);
            write(keepList, keep);
            if (stubList != null) write(stubList, stubs);
            System.out.printf(Locale.ROOT, "%nKeep list: %s (%d classes, %.1f MB extracted)%s%n", keepList, keep.size(),
                    size(jar, keep) / 1e6, stubList == null ? "" : "; stub list: " + stubList + " (" + stubs.size() + " classes)");
        }
    }

    // ---- Reading -------------------------------------------------------------------------------------------------

    static Map<String, Entry> read(Path jarPath) throws IOException {
        Map<String, byte[]> raw = new HashMap<>();
        Map<String, Long> sizes = new HashMap<>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                if (e.isDirectory() || !e.getName().endsWith(".class")) continue;
                String name = e.getName().substring(0, e.getName().length() - 6);
                raw.put(name, zip.getInputStream(e).readAllBytes());
                sizes.put(name, e.getSize());
            }
        }
        Map<String, Entry> jar = new HashMap<>();
        for (var e : raw.entrySet()) {
            ClassInfo info = parse(e.getValue());
            Set<String> refs = info.names.stream().filter(n -> raw.containsKey(n) && !n.equals(e.getKey())).collect(Collectors.toSet());
            Set<String> supers = info.supers.stream().filter(raw::containsKey).collect(Collectors.toSet());
            jar.put(e.getKey(), new Entry(e.getKey(), sizes.get(e.getKey()), refs, supers));
        }
        return jar;
    }

    record ClassInfo(Set<String> names, Set<String> supers) {}

    /** Every class a class file names (class constants and descriptor types), and its superclass and interfaces. */
    static ClassInfo parse(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        in.readInt();
        in.readUnsignedShort();
        in.readUnsignedShort();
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
        Set<String> names = new HashSet<>();
        for (int i = 1; i < count; i++) {
            if (classIndex[i] != 0 && utf8[classIndex[i]] != null) {
                String n = utf8[classIndex[i]];
                if (n.startsWith("[")) addTypes(n, names); else names.add(n);
            }
            if (utf8[i] != null && utf8[i].indexOf(';') >= 0) addTypes(utf8[i], names);
        }
        in.readUnsignedShort();
        in.readUnsignedShort();
        Set<String> supers = new HashSet<>();
        int superIndex = in.readUnsignedShort();
        if (superIndex != 0) supers.add(utf8[classIndex[superIndex]]);
        int interfaces = in.readUnsignedShort();
        for (int i = 0; i < interfaces; i++) supers.add(utf8[classIndex[in.readUnsignedShort()]]);
        return new ClassInfo(names, supers);
    }

    static void addTypes(String descriptor, Set<String> into) {
        Matcher m = TYPE.matcher(descriptor);
        while (m.find()) into.add(m.group(1));
    }

    // ---- Operations, closures, families ---------------------------------------------------------------------------

    static String simple(String internal) { return internal.substring(internal.lastIndexOf('/') + 1); }

    static Set<String> operations(Map<String, Entry> jar) {
        Set<String> simple = jar.keySet().stream().map(JarSplit::simple).collect(Collectors.toSet());
        Set<String> bases = jar.values().stream().flatMap(e -> e.supers().stream()).map(JarSplit::simple).collect(Collectors.toSet());
        return simple.stream().filter(s -> s.endsWith("Request") && !bases.contains(s)
                        && simple.contains(s.substring(0, s.length() - 7) + "Response"))
                .map(s -> s.substring(0, s.length() - 7)).collect(Collectors.toCollection(TreeSet::new));
    }

    static Set<String> seeds(Map<String, Entry> jar, String op) {
        return jar.keySet().stream().filter(k -> {
            String s = simple(k);
            return s.equals(op + "Request") || s.equals(op + "Response") || s.equals(op + "RequestMarshaller")
                    || s.startsWith(op + "Iterable") || s.startsWith(op + "Publisher")
                    || s.startsWith(op + "Request$") || s.startsWith(op + "Response$");
        }).collect(Collectors.toSet());
    }

    static Set<String> closure(Map<String, Entry> jar, Collection<String> seeds, Set<String> stop) {
        Set<String> seen = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>(seeds);
        while (!queue.isEmpty()) {
            String c = queue.poll();
            if (stop.contains(c) || !seen.add(c)) continue;
            Entry e = jar.get(c);
            if (e != null) for (String r : e.refs()) if (!seen.contains(r)) queue.add(r);
        }
        return seen;
    }

    static final Pattern VERBS = Pattern.compile("^(Create|Describe|List|Delete|Update|Stop|Start|Add|Get|Put|Search|Batch\\w*?|Register|Deregister|Associate|Disassociate|Import|Export|Send|Retry|Enable|Disable|Query|Render|Attach|Detach|Invoke|Remove|Accept|Reject|Cancel|Promote|Discover|Rollback|Restore|Copy|Run|Upgrade|Verify|Validate|Tag|Untag)(?=[A-Z])");

    static String resource(String op) {
        String noun = VERBS.matcher(op).replaceFirst("");
        if (noun.isEmpty()) noun = op;
        if (noun.endsWith("ies")) return noun.substring(0, noun.length() - 3) + "y";
        if (noun.endsWith("sses")) return noun.substring(0, noun.length() - 2);
        if (noun.endsWith("s") && !noun.endsWith("ss") && !noun.endsWith("us")) return noun.substring(0, noun.length() - 1);
        return noun;
    }

    static String family(String resource) {
        int i = 0;
        while (i < resource.length() && Character.isUpperCase(resource.charAt(i))) i++;
        while (i < resource.length() && (Character.isLowerCase(resource.charAt(i)) || Character.isDigit(resource.charAt(i)))) i++;
        return resource.substring(0, Math.max(i, 1));
    }

    record Family(String name, Set<String> operations, Set<String> exclusive, Set<String> reached, Set<String> dependsOn) {}

    record Split(Map<String, Entry> jar, Set<String> client, List<Family> families, Set<String> core,
                 Map<String, Set<String>> closures, Set<String> async) {}

    static long size(Map<String, Entry> jar, Collection<String> classes) {
        long s = 0;
        for (String c : classes) { Entry e = jar.get(c); if (e != null) s += e.size(); }
        return s;
    }

    static boolean isAsync(String k) {
        String s = simple(k);
        return s.contains("Async") || (k.contains("/paginators/") && s.contains("Publisher"));
    }

    static Split split(Map<String, Entry> jar, String root) {
        Set<String> rootClasses = jar.keySet().stream().filter(k -> k.substring(0, k.lastIndexOf('/')).equals(root)).collect(Collectors.toSet());
        Set<String> async = jar.keySet().stream().filter(JarSplit::isAsync).collect(Collectors.toSet());
        Set<String> ops = operations(jar);
        Map<String, Set<String>> closures = new TreeMap<>();
        for (String op : ops) closures.put(op, closure(jar, seeds(jar, op), rootClasses));
        Map<String, String> familyOf = new HashMap<>();
        for (String op : ops) familyOf.put(op, family(resource(op)));
        Map<String, Set<String>> reachedBy = new HashMap<>();
        for (var e : closures.entrySet()) for (String c : e.getValue()) reachedBy.computeIfAbsent(c, k -> new HashSet<>()).add(familyOf.get(e.getKey()));
        Map<String, Set<String>> reachedOf = new TreeMap<>();
        for (String op : ops) reachedOf.computeIfAbsent(familyOf.get(op), k -> new HashSet<>()).addAll(closures.get(op));
        reachedOf.values().forEach(s -> s.removeAll(async));
        Set<String> consumers = new HashSet<>();
        for (var e : reachedOf.entrySet()) {
            Set<String> own = e.getValue().stream().filter(c -> reachedBy.get(c).size() == 1).collect(Collectors.toSet());
            if (size(jar, e.getValue()) - size(jar, own) > size(jar, own)) consumers.add(e.getKey());
        }
        Map<String, Set<String>> owners = new HashMap<>();
        for (var e : reachedOf.entrySet()) if (!consumers.contains(e.getKey())) for (String c : e.getValue()) owners.computeIfAbsent(c, k -> new HashSet<>()).add(e.getKey());
        List<Family> families = new ArrayList<>();
        for (var e : reachedOf.entrySet()) {
            String name = e.getKey();
            Set<String> opsOf = ops.stream().filter(o -> familyOf.get(o).equals(name)).collect(Collectors.toCollection(TreeSet::new));
            if (!consumers.contains(name)) {
                Set<String> mine = e.getValue().stream().filter(c -> owners.getOrDefault(c, Set.of()).size() == 1).collect(Collectors.toSet());
                families.add(new Family(name, opsOf, mine, e.getValue(), Set.of()));
            } else {
                Set<String> mine = e.getValue().stream().filter(c -> owners.getOrDefault(c, Set.of()).isEmpty() && reachedBy.get(c).size() == 1).collect(Collectors.toSet());
                Set<String> needs = e.getValue().stream().map(c -> owners.getOrDefault(c, Set.of())).filter(o -> o.size() == 1)
                        .map(o -> o.iterator().next()).collect(Collectors.toCollection(TreeSet::new));
                families.add(new Family(name, opsOf, mine, e.getValue(), needs));
            }
        }
        families.sort(Comparator.comparingLong((Family f) -> size(jar, f.exclusive())).reversed());
        Set<String> core = new HashSet<>(jar.keySet());
        families.forEach(f -> core.removeAll(f.exclusive()));
        core.removeAll(async);
        Set<String> client = new HashSet<>(rootClasses);
        client.removeAll(async);
        return new Split(jar, client, families, core, closures, async);
    }

    // ---- Slimming lists ------------------------------------------------------------------------------------------

    static Set<String> keepList(Map<String, Entry> jar, String root, Set<String> uses) {
        List<String> deep = List.of(root + "/model/", root + "/transform/", root + "/paginators/");
        Set<String> rootClasses = jar.keySet().stream().filter(k -> k.substring(0, k.lastIndexOf('/')).equals(root)).collect(Collectors.toSet());
        Set<String> client = rootClasses.stream().filter(k -> !simple(k).contains("Async")).collect(Collectors.toSet());
        Set<String> keep = new TreeSet<>();
        for (String k : jar.keySet()) if (deep.stream().noneMatch(k::startsWith) && !(rootClasses.contains(k) && simple(k).contains("Async"))) keep.add(k);
        Set<String> named = new HashSet<>();
        for (String c : client) for (String r : jar.get(c).refs()) if (!simple(r).contains("Async") && !simple(r).contains("Publisher")) named.add(r);
        keep.addAll(named);
        for (String k : jar.keySet()) { String s = simple(k); if (s.split("\\$")[0].endsWith("Exception")) keep.add(k); }
        for (String op : uses) keep.addAll(closure(jar, seeds(jar, op).stream().filter(s -> !s.contains("Publisher")).toList(), rootClasses));
        Set<String> outers = keep.stream().map(k -> k.split("\\$")[0]).collect(Collectors.toSet());
        for (String k : jar.keySet()) {
            if (!k.contains("$") || deep.stream().noneMatch(k::startsWith)) continue;
            String outer = k.split("\\$")[0];
            String last = k.substring(k.lastIndexOf('$') + 1);
            if (outers.contains(outer) && named.contains(outer) && (last.equals("Builder") || last.equals("BuilderImpl"))) keep.add(k);
        }
        Deque<String> queue = new ArrayDeque<>(keep);
        while (!queue.isEmpty()) for (String s : jar.getOrDefault(queue.poll(), new Entry("", 0, Set.of(), Set.of())).supers()) if (keep.add(s)) queue.add(s);
        return keep;
    }

    static Set<String> stubs(Map<String, Entry> jar, Set<String> keep, Set<String> uses) {
        Set<String> unused = new HashSet<>(operations(jar));
        unused.removeAll(uses);
        List<String> roles = List.of("Request", "Response", "RequestMarshaller", "Iterable");
        Set<String> out = new TreeSet<>();
        for (String k : keep) {
            String outer = simple(k).split("\\$")[0];
            for (String r : roles) if (outer.endsWith(r) && unused.contains(outer.substring(0, outer.length() - r.length()))) out.add(k);
        }
        return out;
    }

    static void write(Path file, Collection<String> classes) throws IOException {
        Files.writeString(file, classes.stream().sorted().map(c -> c + ".class").collect(Collectors.joining("\n", "", "\n")), StandardCharsets.UTF_8);
    }

    static void writeLists(Split split, Path dir) throws IOException {
        Files.createDirectories(dir);
        write(dir.resolve("core.txt"), split.core());
        write(dir.resolve("async.txt"), split.async());
        StringBuilder tsv = new StringBuilder();
        for (Family f : split.families()) {
            write(dir.resolve("family-" + f.name().toLowerCase(Locale.ROOT) + ".txt"), f.exclusive());
            tsv.append(f.name().toLowerCase(Locale.ROOT)).append('\t').append(String.join(",", f.operations())).append('\t')
                    .append(f.dependsOn().stream().map(s -> s.toLowerCase(Locale.ROOT)).collect(Collectors.joining(","))).append('\n');
        }
        Files.writeString(dir.resolve("families.tsv"), tsv.toString(), StandardCharsets.UTF_8);
    }

    // ---- Report --------------------------------------------------------------------------------------------------

    static String mb(long bytes) { return String.format(Locale.ROOT, "%.1f MB", bytes / 1e6); }

    static String report(Split split, String jarName, Set<String> uses) {
        Map<String, Entry> jar = split.jar();
        StringBuilder out = new StringBuilder();
        long total = size(jar, jar.keySet());
        out.append("# Splitting `").append(jarName).append("`\n\n");
        out.append(String.format(Locale.ROOT, "%d classes, %s extracted; %d operations in %d families.%n%n",
                jar.size(), mb(total), split.closures().size(), split.families().size()));
        out.append(String.format(Locale.ROOT, "- Core jar: %d classes, %s (the synchronous client %s).%n", split.core().size(),
                mb(size(jar, split.core())), mb(size(jar, split.client()))));
        out.append(String.format(Locale.ROOT, "- Async jar: %d classes, %s.%n", split.async().size(), mb(size(jar, split.async()))));
        List<Family> consumers = split.families().stream().filter(f -> !f.dependsOn().isEmpty()).toList();
        if (!consumers.isEmpty()) out.append("- Families depending on others' jars: ")
                .append(consumers.stream().map(f -> f.name() + " (" + f.dependsOn().size() + ")").collect(Collectors.joining(", "))).append(".\n");
        out.append("\n| Family | Operations | Classes | Its jar | Reached in all |\n| --- | ---: | ---: | ---: | ---: |\n");
        for (Family f : split.families()) out.append(String.format(Locale.ROOT, "| %s | %d | %d | %s | %s |%n", f.name(),
                f.operations().size(), f.exclusive().size(), mb(size(jar, f.exclusive())), mb(size(jar, f.reached()))));
        if (!uses.isEmpty()) {
            Set<String> known = uses.stream().filter(split.closures()::containsKey).collect(Collectors.toCollection(TreeSet::new));
            List<Family> used = split.families().stream().filter(f -> f.operations().stream().anyMatch(known::contains)).toList();
            LinkedHashMap<String, Family> all = new LinkedHashMap<>();
            used.forEach(f -> all.put(f.name(), f));
            for (Family f : split.families()) for (Family u : used) if (u.dependsOn().contains(f.name())) all.put(f.name(), f);
            Set<String> needed = new HashSet<>(split.core());
            all.values().forEach(f -> needed.addAll(f.exclusive()));
            Set<String> minimal = new HashSet<>(split.client());
            for (String op : known) for (String c : split.closures().get(op)) if (!split.async().contains(c)) minimal.add(c);
            out.append("\n## One user: ").append(String.join(", ", known)).append("\n\n");
            out.append("| Layout | Classes | Extracted |\n| --- | ---: | ---: |\n");
            out.append(String.format(Locale.ROOT, "| The whole jar | %d | %s |%n", jar.size(), mb(total)));
            out.append(String.format(Locale.ROOT, "| Core and the families used (%s) | %d | %s |%n", String.join(", ", all.keySet()), needed.size(), mb(size(jar, needed))));
            out.append(String.format(Locale.ROOT, "| Lower bound: the synchronous client and these operations' closures | %d | %s |%n", minimal.size(), mb(size(jar, minimal))));
        }
        return out.toString();
    }
}
