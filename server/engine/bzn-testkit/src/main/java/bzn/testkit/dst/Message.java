package bzn.testkit.dst;

/** Một thông điệp trên mạng giả. {@code payload} nên là record bất biến có toString tất định. */
public record Message(String from, String to, Object payload, long sentAt) {
}
