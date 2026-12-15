package bzn.cell;

import bzn.protocol.internal.wallet.v1alpha1.EscrowCommand;
import bzn.protocol.internal.wallet.v1alpha1.EscrowReply;
import bzn.protocol.internal.wallet.v1alpha1.EscrowReply.Stage;
import bzn.wallet.pg.PgWalletService;
import bzn.wallet.pg.TableEscrow;
import com.google.protobuf.InvalidProtocolBufferException;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.Message;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Tách khỏi đường nhận lệnh của người chơi. Chủ ví kiểm lại đời phân vùng tại lúc ghi. */
public final class EscrowRoutes implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(EscrowRoutes.class.getName());
    private final Connection nats;
    private final Dispatcher dispatcher;
    private final TableEscrow escrow;
    static final int MAX_IN_FLIGHT = 3;
    private final TableJobs jobs = new TableJobs(32);
    private final Semaphore connections = new Semaphore(MAX_IN_FLIGHT, true);
    private static final EscrowReply PENDING = EscrowReply.newBuilder().setStage(Stage.STAGE_PENDING).build();

    public EscrowRoutes(Connection nats, String region, String node, PgWalletService wallet) {
        this.nats = nats;
        escrow = new TableEscrow(wallet);
        dispatcher = nats.createDispatcher(this::receive);
        dispatcher.subscribe(subject(region, node));
    }

    static String subject(String region, String node) {
        return WalletCommandRoutes.subject(region, node) + ".escrow";
    }

    private void receive(Message message) {
        if (message.getReplyTo() == null) return;
        var inbox = message.getReplyTo();
        try {
            if (message.getData().length <= 65536) {
                var cmd = EscrowCommand.parseFrom(message.getData());
                if (cmd.getTableId() > 0 && cmd.getOperationCase() != EscrowCommand.OperationCase.OPERATION_NOT_SET) {
                    // Phòng vẫn giữ lệnh bền. Chỉ xác nhận đã xong sau khi ghi thành công.
                    if (!jobs.start(cmd.getTableId(), () -> process(inbox, cmd))) {
                        nats.publish(inbox, PENDING.toByteArray());
                    }
                    return;
                }
            }
        } catch (InvalidProtocolBufferException failure) {
            LOG.log(System.Logger.Level.WARNING, "Không đọc được lệnh ký quỹ", failure);
        }
        nats.publish(inbox, EscrowReply.getDefaultInstance().toByteArray());
    }

    private void process(String inbox, EscrowCommand cmd) {
        var reply = EscrowReply.getDefaultInstance();
        try {
            // Chờ tối đa một nhịp quét của bàn khi nhiều ghế gửi cùng lúc.
            if (connections.tryAcquire(250, TimeUnit.MILLISECONDS)) {
                try {
                    reply = execute(cmd);
                } finally {
                    connections.release();
                }
            } else {
                reply = PENDING;
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            return;
        } catch (SQLException | RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Chưa xác nhận được ký quỹ", failure);
        }
        nats.publish(inbox, reply.toByteArray());
    }

    private EscrowReply execute(EscrowCommand cmd) throws SQLException {
        var key = UUID.fromString(cmd.getActionId());
        long table = cmd.getTableId();
        var result = EscrowReply.newBuilder();
        switch (cmd.getOperationCase()) {
            case BUY_IN -> {
                var order = cmd.getBuyIn();
                var seat = escrow.buyIn(key, table, order.getPosition(), order.getUserId(), order.getCurrency(), order.getAmount());
                result.setStage(switch (seat.phase()) {
                    case ACTIVE -> Stage.STAGE_FUNDED;
                    case DECLINED -> Stage.STAGE_DECLINED;
                    default -> Stage.STAGE_PENDING;
                }).setAmount(seat.balance());
            }
            case CASH_OUT -> {
                var order = cmd.getCashOut();
                var seat = escrow.cashOut(key, table, UUID.fromString(order.getEntryId()), order.getUserId());
                if (seat.phase() == TableEscrow.Phase.CLOSED) {
                    result.setStage(Stage.STAGE_RETURNED).setAmount(seat.cashOut());
                } else {
                    result.setStage(Stage.STAGE_PENDING);
                }
            }
            case SETTLE -> {
                var order = cmd.getSettle();
                var changes = new HashMap<UUID, Long>();
                order.getChangesMap().forEach((id, n) -> changes.put(UUID.fromString(id), n));
                if (changes.size() != order.getChangesCount()) throw new IllegalArgumentException("Mã ghế trùng");
                escrow.settle(key, table, order.getRound(), changes, order.getFee());
                result.setStage(Stage.STAGE_SETTLED);
            }
            case OPERATION_NOT_SET -> throw new IllegalArgumentException("Thiếu nghiệp vụ");
        }
        return result.build();
    }

    @Override
    public void close() {
        try {
            nats.closeDispatcher(dispatcher);
        } finally {
            jobs.close();
        }
    }
}
