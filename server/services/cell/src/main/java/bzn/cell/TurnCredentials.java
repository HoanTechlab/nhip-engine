package bzn.cell;

import bzn.protocol.client.v1alpha1.VoiceAccess;

/** Cấp quyền tạm thời cho ghế đã xác thực. Không chuyển khóa gốc xuống máy khách. */
interface TurnCredentials extends AutoCloseable {
    boolean grant(VoiceAccess.Builder access, long now, long user);

    @Override default void close() {}
}
