package bzn.cell;

import bzn.core.money.Currency;
import bzn.protocol.client.v1alpha1.CurrencyDisplay;
import java.text.Normalizer;
import java.util.List;

/** Nhãn công khai, đọc một lần khi khởi động. Không đổi số dư, đơn vị hoặc quyền giao dịch. */
final class CurrencyCatalog {
    private CurrencyCatalog() {}

    static List<CurrencyDisplay> parse(String input) {
        if (input == null || input.isBlank()) return List.of();
        if (input.length() > 512) throw invalid();
        var rows = input.split(";", -1);
        if (rows.length != 2) throw invalid();
        var first = parseRow(rows[0]);
        var second = parseRow(rows[1]);
        if (first.getCurrencyValue() == second.getCurrencyValue()
                || first.getNameVi().equalsIgnoreCase(second.getNameVi())
                || first.getNameEn().equalsIgnoreCase(second.getNameEn())
                || first.getSymbol().equalsIgnoreCase(second.getSymbol())) throw invalid();
        return first.getCurrencyValue() == Currency.VIN.code() ? List.of(first, second) : List.of(second, first);
    }

    private static CurrencyDisplay parseRow(String row) {
        var parts = row.split("[|]", -1);
        if (parts.length != 5) throw invalid();
        Currency code = switch (parts[0].strip()) {
            case "1" -> Currency.VIN;
            case "2" -> Currency.XU;
            default -> throw invalid();
        };
        return CurrencyDisplay.newBuilder().setCurrencyValue(code.code())
                .setNameVi(label(parts[1], 40)).setNameEn(label(parts[2], 40))
                .setSymbol(label(parts[3], 8)).setIcon(parts[4].isEmpty() ? "" : label(parts[4], 12)).build();
    }

    private static String label(String raw, int limit) {
        var value = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (value.isBlank() || value.codePointCount(0, value.length()) > limit
                || value.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '<' || c == '>'
                        || (c >= 0x2028 && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069))) throw invalid();
        return value;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("BZN_CURRENCY_DISPLAY cần hai mã 1 và 2 với tên và ký hiệu phân biệt");
    }
}
