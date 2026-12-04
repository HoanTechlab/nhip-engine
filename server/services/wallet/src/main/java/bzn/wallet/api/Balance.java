package bzn.wallet.api;

/** Số dư một loại tiền; client nhận nếu (epoch, version) không nhỏ hơn giá trị đang giữ (kế hoạch 5.3). */
public record Balance(int currency, long available, long held, long epoch, long version) {
}
