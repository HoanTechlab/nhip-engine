package bzn.cell;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class CurrencyCatalogTest {
    private static final String GOLD = "1|Vàng|Gold|G|🪙";
    private static final String GEM = "2|Ngọc|Gems|N|💎";

    @Test
    void keyedByLedgerCodeEvenIfReordered() {
        assertThat(CurrencyCatalog.parse(null)).isEmpty();
        assertThat(CurrencyCatalog.parse("")).isEmpty();
        var labels = CurrencyCatalog.parse(GEM + ";" + GOLD);
        assertThat(labels).extracting(v -> v.getCurrencyValue()).containsExactly(1, 2);
        assertThat(labels.getFirst().getNameVi()).isEqualTo("Vàng");
        assertThat(labels.getFirst().getNameEn()).isEqualTo("Gold");
        assertThat(labels.getLast().getSymbol()).isEqualTo("N");
        assertThat(labels.getLast().getIcon()).isEqualTo("💎");
        assertThat(CurrencyCatalog.parse(GOLD + ";2|Ngọc|Gems|N|").getLast().getIcon()).isEmpty();
    }

    @Test
    void invalidConfigurationNeverSilentlyExposesAnotherUnit() {
        for (String invalid : new String[] {GOLD, GOLD + ";" + GEM + ";3|A|B|C|",
                "1|A|B|C|", "3|Ngọc|Gems|N|", "2|Vàng|Gems|N|", "2|Ngọc|gold|N|",
                "2|Ngọc|Gems|g|", "2| |Gems|N|", "2|Ngọc|Gems|N|<img>", "2|Ngọc|Gems|N|\u202e",
                "2|" + "a".repeat(41) + "|Gems|N|"}) {
            assertThatThrownBy(() -> CurrencyCatalog.parse(GOLD + ";" + invalid))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("BZN_CURRENCY_DISPLAY");
        }
        assertThatThrownBy(() -> CurrencyCatalog.parse(GOLD)).isInstanceOf(IllegalArgumentException.class);
    }
}
