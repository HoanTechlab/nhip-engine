package bzn.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Quy tắc kiến trúc (CI chặn merge khi vi phạm). Game và lõi engine không tự tạo luồng, không khoá,
 * không đọc đồng hồ thật ngoài SystemClock, không dùng số thực cho tiền; mã main không phụ thuộc testkit.
 * Mã sinh từ .proto (bzn.protocol..) và testkit được loại trừ khỏi các quy tắc về luồng.
 */
class ArchitectureRulesTest {

    private static final DescribedPredicate<JavaClass> JOURNALED = DescribedPredicate.describe(
            "bzn.cluster.room.Journaled", c -> c.getFullName().equals("bzn.cluster.room.Journaled"));

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("bzn");
    }

    @Test
    void onlySystemClockReadsTheRealClock() {
        ArchRule rule = noClasses().that().resideOutsideOfPackages("bzn.protocol..", "bzn.testkit..")
                .and().doNotHaveFullyQualifiedName("bzn.core.time.SystemClock")
                .should().callMethod(System.class, "currentTimeMillis")
                .orShould().callMethod(System.class, "nanoTime")
                .orShould().callMethod(java.time.Instant.class, "now")
                .because("thời gian đi qua bzn.core.time.Clock để DST thay được đồng hồ");
        rule.check(classes);
    }

    @Test
    void engineAndGamesDoNotStartTheirOwnThreads() {
        ArchRule rule = noClasses().that().resideInAnyPackage("bzn.core..", "bzn.journal..", "bzn.cluster..", "bzn.games..")
                .should().callConstructor(Thread.class, Runnable.class)
                .orShould().callMethod(Thread.class, "start")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.util.concurrent.Executors")
                .because("luồng do runtime quản lý; actor phòng xử lý tuần tự");
        rule.allowEmptyShould(true).check(classes);
    }

    @Test
    void clusterLogicDoesNotLock() {
        noClasses().that().resideInAPackage("bzn.cluster..")
                .should().dependOnClassesThat().resideInAPackage("java.util.concurrent.locks..")
                .because("RoomHost và NodeAgent chạy đơn luồng trên hộp thư; cùng mã chạy trong DST")
                .check(classes);
        noMethods().that().areDeclaredInClassesThat().resideInAPackage("bzn.cluster..")
                .should().haveModifier(JavaModifier.SYNCHRONIZED)
                .check(classes);
    }

    @Test
    void onlyRoomHostMarksAValueAsJournaled() {
        // ADR-0006: cổng ví chỉ nhận Journaled<...>; giá trị này chỉ được tạo sau khi lệnh ghi journal đã commit.
        noClasses().that().doNotHaveFullyQualifiedName("bzn.cluster.room.RoomHost")
                .and().doNotHaveFullyQualifiedName("bzn.cluster.room.Journaled")
                .should().callMethod("bzn.cluster.room.Journaled", "committed", Object.class.getName(), "long",
                        "long", "long")
                .orShould().callConstructorWhere(JavaConstructorCall.Predicates.target(
                        com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner(JOURNALED)))
                .because("giá trị Journaled chỉ được tạo sau khi bản ghi journal đã commit")
                .check(classes);
    }

    @Test
    void onlyRoomHostMayWriteRoomEventsOrDispatchMoney() {
        String port = "bzn.cluster.room.RoomIo";
        String journaled = "bzn.cluster.room.Journaled";
        noClasses().that().resideInAPackage("bzn.cluster.room..")
                .and().doNotHaveFullyQualifiedName("bzn.cluster.room.RoomHost")
                .should().callMethod(port, "append", "long", "long", "long", "bzn.cluster.room.JournalRecord")
                .orShould().callMethod(port, "saveSnapshot", "long", "bzn.journal.Snapshot")
                .orShould().callMethod(port, "hold", journaled)
                .orShould().callMethod(port, "cancel", journaled)
                .orShould().callMethod(port, "settle", journaled)
                .orShould().callMethod(port, "spin", journaled)
                .because("mọi loại phòng đi qua cùng hàng ghi và chỉ gọi ví sau khi có sự kiện bền")
                .check(classes);
    }

    @Test
    void gamesDoNotLock() {
        ArchRule noLocks = noClasses().that().resideInAPackage("bzn.games..")
                .should().dependOnClassesThat().resideInAPackage("java.util.concurrent.locks..")
                .because("logic game chạy trong actor, không cần khoá");
        noLocks.allowEmptyShould(true).check(classes);
        ArchRule noSynchronized = noMethods().that().areDeclaredInClassesThat().resideInAPackage("bzn.games..")
                .should().haveModifier(JavaModifier.SYNCHRONIZED);
        noSynchronized.allowEmptyShould(true).check(classes);
    }

    @Test
    void moneyIsNeverAFloatingPointNumber() {
        ArchRule rule = fields().that().areDeclaredInClassesThat()
                .resideInAnyPackage("bzn.core.money..", "bzn.wallet..", "bzn.games..")
                .should().notHaveRawType(double.class)
                .andShould().notHaveRawType(float.class)
                .andShould().notHaveRawType(Double.class)
                .andShould().notHaveRawType(Float.class)
                .because("tiền là số nguyên theo đơn vị nhỏ nhất");
        rule.allowEmptyShould(true).check(classes);
    }

    @Test
    void engineAndServicesAreIndependentOfGames() {
        noClasses().that().resideOutsideOfPackage("bzn.games..")
                .should().dependOnClassesThat().resideInAPackage("bzn.games..")
                .because("chỉ môi trường thử nạp module game qua GameModule")
                .check(classes);
        noClasses().that().resideInAPackage("bzn.games..")
                .should().dependOnClassesThat().resideInAnyPackage("bzn.cell..", "bzn.gateway..", "bzn.wallet..",
                        "bzn.journal..", "bzn.runtime..", "io.nats..", "java.sql..", "javax.sql..",
                        "java.net..", "javax.net..", "io.netty..", "org.postgresql..")
                .check(classes);
    }

    @Test
    void productionCodeDoesNotDependOnTestkit() {
        noClasses().that().resideOutsideOfPackage("bzn.testkit..")
                .should().dependOnClassesThat().resideInAPackage("bzn.testkit..")
                .check(classes);
    }
}
