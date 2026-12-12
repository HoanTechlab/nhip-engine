package bzn.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import bzn.core.money.Currency;
import bzn.protocol.client.v1alpha1.BalanceEvent;
import bzn.protocol.client.v1alpha1.Envelope;
import bzn.protocol.client.v1alpha1.EnvelopeProto;
import bzn.protocol.client.v1alpha1.InstantProto;
import bzn.protocol.client.v1alpha1.RoundProto;
import bzn.protocol.client.v1alpha1.StateProto;
import bzn.protocol.client.v1alpha1.WalletOp;
import bzn.protocol.common.v1alpha1.Balance;
import com.google.protobuf.Descriptors.EnumDescriptor;
import com.google.protobuf.Descriptors.EnumValueDescriptor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProtocolContractTest {

    private static final Path TESTDATA = Path.of(System.getProperty("bzn.protocol.testdata"));

    /** Khung mẫu dùng chung với test TypeScript: hai phía phải mã hoá ra cùng byte. */
    static Envelope sampleBalanceEvent() {
        BalanceEvent event = BalanceEvent.newBuilder()
                .setEventId("019ae9a4-3c00-7000-8000-000000000001")
                .setBalance(Balance.newBuilder()
                        .setCurrency(bzn.protocol.common.v1alpha1.Currency.CURRENCY_VIN)
                        .setAmount(123_456_789_012L)
                        .setEpoch(3)
                        .setVersion(17))
                .build();
        return Envelope.newBuilder()
                .setOp(WalletOp.WALLET_OP_BALANCE_EVENT_VALUE)
                .setSeq(42)
                .setBody(event.toByteString())
                .build();
    }

    @Test
    void sampleEnvelopeMatchesSharedFixture() throws Exception {
        String expected = Files.readString(TESTDATA.resolve("envelope_balance_event.hex")).strip();
        String actual = HexFormat.of().formatHex(sampleBalanceEvent().toByteArray());
        assertThat(actual).as("fixture protocol/testdata/envelope_balance_event.hex").isEqualTo(expected);

        Envelope parsed = Envelope.parseFrom(HexFormat.of().parseHex(expected));
        BalanceEvent event = BalanceEvent.parseFrom(parsed.getBody());
        assertThat(parsed.getOp()).isEqualTo(1001);
        assertThat(event.getBalance().getAmount()).isEqualTo(123_456_789_012L);
    }

    @Test
    void everyOpEnumStaysInsideItsBlockAndCodesAreGloballyUnique() {
        Map<Integer, String> seen = new HashMap<>();
        List<EnumDescriptor> enums = java.util.stream.Stream
                .of(EnvelopeProto.getDescriptor(), RoundProto.getDescriptor(), InstantProto.getDescriptor(),
                        StateProto.getDescriptor())
                .flatMap(file -> file.getEnumTypes().stream()).filter(type -> type.getName().endsWith("Op")).toList();
        assertThat(enums).extracting(EnumDescriptor::getName)
                .containsExactly("SystemOp", "WalletOp", "RoundOp", "InstantOp", "StateOp");
        for (EnumDescriptor e : enums) {
            assertThat(e.getOptions().hasExtension(EnvelopeProto.opBlock)).as(e.getFullName()).isTrue();
            int block = e.getOptions().getExtension(EnvelopeProto.opBlock);
            for (EnumValueDescriptor v : e.getValues()) {
                if (v.getNumber() == 0) {
                    continue;
                }
                assertThat(v.getNumber() / 1000).as(v.getFullName()).isEqualTo(block);
                assertThat(seen.put(v.getNumber(), v.getFullName())).as("duplicate op " + v.getNumber()).isNull();
            }
        }
    }

    @Test
    void currencyCodesMatchCore() {
        for (Currency c : Currency.values()) {
            assertThat(bzn.protocol.common.v1alpha1.Currency.forNumber(c.code()).name())
                    .isEqualTo("CURRENCY_" + c.name());
        }
    }
}
