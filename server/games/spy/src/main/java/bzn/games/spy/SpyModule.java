package bzn.games.spy;

import bzn.cluster.room.GameModule;
import bzn.cluster.room.StateRules;
import bzn.social.SocialTurns;
import java.util.List;

public final class SpyModule implements GameModule {
    // Chỉ cần danh mục khi mở trận. Sau đó mọi lệnh đều đọc hai từ đã chốt trong SavedMatch.
    private static final List<List<String>> PAIRS = List.of(
            List.of("Cà phê", "Trà sữa"), List.of("Bánh mì", "Hamburger"), List.of("Phở", "Bún bò"),
            List.of("Xe đạp", "Xe máy"), List.of("Sân bay", "Nhà ga"), List.of("Mưa", "Tuyết"),
            List.of("Mặt trăng", "Mặt trời"), List.of("Biển", "Hồ bơi"), List.of("Bút chì", "Bút bi"),
            List.of("Mèo", "Chó"), List.of("Dưa hấu", "Thanh long"), List.of("Nến", "Đèn pin"),
            List.of("Thư viện", "Nhà sách"), List.of("Tủ lạnh", "Máy lạnh"), List.of("Guitar", "Piano"),
            List.of("Bóng đá", "Bóng rổ"), List.of("Đồng hồ", "Lịch"), List.of("Kính râm", "Mũ rộng vành"));

    @Override public String id() { return "spy"; }

    @Override
    public StateRules.Timed create(Context context) {
        if (!java.util.Objects.equals(SpyModule.class.getProtectionDomain().getCodeSource(),
                SocialTurns.class.getProtectionDomain().getCodeSource())) {
            throw new IllegalStateException("Hàm xếp lượt phải nằm trong gói luật đã kiểm");
        }
        return new SpyRules(PAIRS, context.random());
    }
}
