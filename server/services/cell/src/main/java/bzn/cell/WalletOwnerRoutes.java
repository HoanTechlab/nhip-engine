package bzn.cell;

import bzn.protocol.internal.wallet.v1alpha1.WalletOwnerRequest;
import bzn.protocol.internal.wallet.v1alpha1.WalletOwnerResponse;
import bzn.wallet.api.AccountIds;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.sql.SQLException;
import javax.sql.DataSource;

/** Cung cấp tuyến đến chủ ví ở bản chính PostgreSQL. Một yêu cầu chỉ tới một replica tra cứu. */
public final class WalletOwnerRoutes implements AutoCloseable {

    private final Connection nats;
    private final DataSource database;
    private final boolean managed;
    private final Dispatcher dispatcher;

    public WalletOwnerRoutes(Connection nats, String region, DataSource database) {
        this(nats, region, database, false);
    }

    WalletOwnerRoutes(Connection nats, String region, DataSource database, boolean managed) {
        String subject = subject(region);
        this.nats = nats;
        this.database = database;
        this.managed = managed;
        this.dispatcher = nats.createDispatcher(this::reply);
        dispatcher.subscribe(subject, "wallet-directory");
    }

    static String subject(String region) {
        WalletCommandRoutes.validateRegion(region);
        return "wallet." + region + ".owner.v1";
    }

    private void reply(Message message) {
        String inbox = message.getReplyTo();
        if (inbox == null) {
            return;
        }
        var response = WalletOwnerResponse.getDefaultInstance();
        byte[] bytes = message.getData();
        if (bytes != null && bytes.length <= 16) {
            try {
                var request = WalletOwnerRequest.parseFrom(bytes);
                if (request.hasPartition() && request.getPartition() >= 0 && request.getPartition() < AccountIds.PARTITIONS) {
                    response = find(request.getPartition());
                }
            } catch (InvalidProtocolBufferException | SQLException e) {
                // directory_read=false báo tra cứu thất bại, để bên gọi giữ trạng thái chưa rõ.
            }
        }
        nats.publish(inbox, response.toByteArray());
    }

    private WalletOwnerResponse find(int partition) throws SQLException {
        String sql = managed
                ? """
                SELECT w.node_id, h.owner_epoch FROM partition_head h
                LEFT JOIN wallet_worker w ON w.node_id = h.owner_node AND w.expires_at > statement_timestamp()
                WHERE h.partition_id = ?
                """
                : "SELECT owner_node, owner_epoch FROM partition_head WHERE partition_id = ?";
        try (var conn = database.getConnection(); var statement = conn.prepareStatement(sql)) {
            statement.setInt(1, partition);
            statement.setQueryTimeout(2);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return WalletOwnerResponse.getDefaultInstance();
                }
                var response = WalletOwnerResponse.newBuilder().setDirectoryRead(true).setOwnerEpoch(rows.getLong(2));
                String owner = rows.getString(1);
                if (owner != null) {
                    response.setNodeId(owner);
                }
                return response.build();
            }
        }
    }

    @Override
    public void close() {
        nats.closeDispatcher(dispatcher);
    }
}
