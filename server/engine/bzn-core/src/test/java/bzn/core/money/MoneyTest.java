package bzn.core.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void addsAndSubtractsSameCurrency() {
        Money a = Money.of(Currency.VIN, 1_000);
        assertThat(a.plus(Money.of(Currency.VIN, 250))).isEqualTo(Money.of(Currency.VIN, 1_250));
        assertThat(a.minus(Money.of(Currency.VIN, 1_500)).isNegative()).isTrue();
    }

    @Test
    void rejectsMixedCurrencies() {
        assertThatThrownBy(() -> Money.of(Currency.VIN, 1).plus(Money.of(Currency.XU, 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void detectsOverflow() {
        assertThatThrownBy(() -> Money.of(Currency.XU, Long.MAX_VALUE).plus(Money.of(Currency.XU, 1)))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void currencyCodesAreStable() {
        assertThat(Currency.VIN.code()).isEqualTo(1);
        assertThat(Currency.XU.code()).isEqualTo(2);
        assertThat(Currency.fromCode(2)).isEqualTo(Currency.XU);
    }
}
