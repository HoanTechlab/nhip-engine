package bzn.cell;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Ghim phiên bản và toàn bộ gói luật, bao gồm thư viện nghiệp vụ và dữ liệu nhúng. */
final class RulePins {
    private record Pin(int version, String sha) {}
    private final Map<String, Pin> pins = new HashMap<>();
    private final Set<String> seen = new HashSet<>();

    static RulePins parse(String setting) {
        var result = new RulePins();
        if (setting == null) return result;
        for (String part : setting.split(",", -1)) {
            String[] fields = part.strip().split(":", -1);
            if (fields.length != 3 || !fields[0].matches("[a-z][a-z0-9-]{0,62}")
                    || !fields[1].matches("[1-9][0-9]{0,9}") || !fields[2].matches("[a-f0-9]{64}")
                    || result.pins.putIfAbsent(fields[0], new Pin(Integer.parseInt(fields[1]), fields[2])) != null) {
                throw new IllegalArgumentException("BZN_ROOM_RULE_PINS cần mỗi mã trò, phiên bản và mã băm đúng một lần");
            }
        }
        return result;
    }

    void checkPackage(String id, String sha) {
        if (pins.isEmpty()) return;
        Pin expected = pins.get(id);
        if (expected == null || !expected.sha.equals(sha)) {
            throw new IllegalArgumentException("Gói luật không khớp cấu hình cho " + id);
        }
        seen.add(id);
    }

    void checkVersion(String id, int version) {
        if (!pins.isEmpty() && pins.get(id).version != version) {
            throw new IllegalArgumentException("Sai phiên bản luật của " + id);
        }
    }

    void checkUsed() {
        if (!seen.equals(pins.keySet())) throw new IllegalArgumentException("Ghim gói luật ngoài danh mục phòng");
    }
}
