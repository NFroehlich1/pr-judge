package io.github.prjudge.ai;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Read the trusted catalogue packaged at build time, never the copy in a pull request. */
final class Rubric {
    private static final String QUALITY = resource("/quality-criteria.md");
    private static final String SECURITY = resource("/profiles/web-security.md");
    static final Map<String, String> NAMES = names();

    static final Map<String, String> CRITERIA = criteria();

    private Rubric() {}

    private static Map<String, String> criteria() {
        var labels = new LinkedHashMap<String, String>();
        for (String line : resource("/public-criteria.txt").lines().toList()) {
            var entry = line.split(" ", 2);
            String id = entry[0];
            if (!id.matches("Q[0-9]{2}[.][0-9]{2}") || !NAMES.containsKey(category(id))
                    || entry.length != 2 || entry[1].isBlank() || labels.put(id, entry[1]) != null) {
                throw new IllegalStateException("Invalid public review criterion");
            }
        }
        if (labels.size() != 137) throw new IllegalStateException("Incomplete public catalogue");
        return Collections.unmodifiableMap(labels);
    }

    static String category(String criterion) {
        return criterion.substring(0, 3);
    }

    static List<String> expand(List<String> categories) {
        var required = new ArrayList<String>();
        for (String criterion : CRITERIA.keySet()) {
            if (categories.contains(category(criterion))) required.add(criterion);
        }
        categories.stream().filter(id -> id.startsWith("A")).forEach(required::add);
        return List.copyOf(required);
    }

    private static String resource(String name) {
        try (var stream = Rubric.class.getResourceAsStream(name)) {
            if (stream == null) throw new IllegalStateException("Missing review catalogue");
            return new String(stream.readAllBytes(), UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Unreadable review catalogue", failure);
        }
    }

    static String instructions(boolean web) {
        String criteria = QUALITY.substring(QUALITY.indexOf("## Q01"));
        if (web) criteria += "\nOWASP Top 10:2025\n" + SECURITY.lines()
                .filter(line -> line.startsWith("| Q")).collect(Collectors.joining("\n"));
        return criteria;
    }

    private static Map<String, String> names() {
        var names = new LinkedHashMap<String, String>();
        var categories = Pattern.compile("(?m)^## (Q\\d\\d) (.+)$").matcher(QUALITY);
        while (categories.find()) names.put(categories.group(1), categories.group(2));
        var risks = Pattern.compile("\\| (A\\d\\d) ([^|]+) \\|").matcher(SECURITY);
        while (risks.find()) names.put(risks.group(1), risks.group(2));
        return Map.copyOf(names);
    }
}
