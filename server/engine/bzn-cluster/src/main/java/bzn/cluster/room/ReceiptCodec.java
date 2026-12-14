package bzn.cluster.room;

import bzn.cluster.room.RoomHost.BetReply;
import bzn.cluster.room.RoomHost.BetStatus;
import bzn.cluster.room.RoomHost.CommandReply;
import bzn.cluster.room.RoomHost.CommandStatus;
import bzn.cluster.room.RoomHost.PlaceBet;
import bzn.cluster.room.RoomHost.PlaySpin;
import bzn.cluster.room.RoomHost.SettlementReply;
import bzn.cluster.room.RoomHost.SettlementStatus;
import bzn.cluster.room.RoomHost.SpinReply;
import bzn.cluster.room.RoomHost.SpinStatus;
import bzn.journal.StoredReceipt;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Băm đúng trường đầu vào do người chơi chọn. Không băm kết quả rút, mã chuyển tiền hay đồng hồ. */
final class ReceiptCodec {
    private ReceiptCodec() { }

    static byte[] hash(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] betHash(long user, long round, int currency, long amount, int selection) {
        return hash(BetRoomCodec.write(out -> {
            out.writeLong(user);
            out.writeLong(round);
            out.writeInt(currency);
            out.writeLong(amount);
            out.writeInt(selection);
        }));
    }

    static StoredReceipt bet(BetLedger.Bet bet, BetLedger.Settlement settlement) {
        var i = bet.intent();
        if (!bet.status().resolved() || bet.status() == BetLedger.Status.HELD
                && (settlement == null || settlement.stage() != BetLedger.SettlementStage.FINISHED)) {
            throw new IllegalStateException("Không lưu trữ vé chưa chốt");
        }
        byte[] body = BetRoomCodec.write(out -> {
            out.writeLong(i.round());
            out.writeByte(bet.status().ordinal());
            out.writeLong(settlement == null ? -1 : settlement.payout());
        });
        return new StoredReceipt(i.actionId(), i.userId(), i.transferId(), BetRoomCodec.BET_INTENT, bet.intentSeq(),
                betHash(i.userId(), i.round(), i.currency(), i.amount(), i.selection()), body);
    }

    static BetReply replayBet(StoredReceipt row, PlaceBet cmd, long currentRound) {
        if (row.kind() != BetRoomCodec.BET_INTENT || row.userId() != cmd.userId()
                || !MessageDigest.isEqual(row.inputHash(), betHash(cmd.userId(), cmd.round(), cmd.currency(),
                        cmd.amount(), cmd.selection()))) {
            return new BetReply(cmd.actionId(), BetStatus.MISMATCH, null, currentRound);
        }
        return BetRoomCodec.read(row.reply(), in -> {
            long round = in.readLong();
            var status = switch (BetLedger.Status.values()[in.readUnsignedByte()]) {
                case HELD -> BetStatus.HELD;
                case REJECTED -> BetStatus.REJECTED;
                case EXCLUDED -> BetStatus.EXCLUDED;
                default -> throw new IllegalStateException("Biên nhận chưa kết thúc");
            };
            in.readLong();
            return new BetReply(row.actionId(), status, row.transferId(), round);
        });
    }

    static SettlementReply replaySettlement(StoredReceipt row, long payout) {
        if (row.kind() != BetRoomCodec.BET_INTENT) {
            return new SettlementReply(row.transferId(), SettlementStatus.INVALID);
        }
        return BetRoomCodec.read(row.reply(), in -> {
            in.readLong();
            in.readUnsignedByte();
            long previous = in.readLong();
            var status = previous < 0 ? SettlementStatus.INVALID
                    : previous == payout ? SettlementStatus.FINISHED : SettlementStatus.MISMATCH;
            return new SettlementReply(row.transferId(), status);
        });
    }

    private static byte[] spinHash(long user, int currency, long amount, String parametersHash) {
        return hash(BetRoomCodec.write(out -> {
            out.writeLong(user);
            out.writeInt(currency);
            out.writeLong(amount);
            if (!parametersHash.isEmpty()) out.writeUTF(parametersHash);
        }));
    }

    static StoredReceipt spin(BetLedger.Spin spin) {
        var i = spin.intent();
        byte version = (byte) (!i.parametersHash().isEmpty() ? 3 : i.rulesVersion() == 1 ? 1 : 2);
        var body = BetRoomCodec.write(version, out -> {
            if (version == 3) {
                BetRoomCodec.writeParameterizedSpin(out, i);
            } else if (version == 1) {
                BetRoomCodec.writeSpin(out, i, false);
            } else {
                BetRoomCodec.writeVersionedSpin(out, i);
            }
            BetRoomCodec.writeSpinOutcome(out, spin.outcome());
        });
        return new StoredReceipt(i.actionId(), i.userId(), i.transferId(), BetRoomCodec.SPIN_INTENT, spin.seq(),
                spinHash(i.userId(), i.currency(), i.amount(), i.parametersHash()), body);
    }

    static SpinReply replaySpin(StoredReceipt row, PlaySpin cmd) {
        if (row.kind() != BetRoomCodec.SPIN_INTENT || row.userId() != cmd.userId()
                || !MessageDigest.isEqual(row.inputHash(), spinHash(cmd.userId(), cmd.currency(), cmd.amount(), cmd.parametersHash()))) {
            return new SpinReply(SpinStatus.MISMATCH, null, 0);
        }
        byte[] payload = row.reply();
        byte version = payload.length > 0 ? payload[0] : 0;
        return BetRoomCodec.read(payload, version, in -> {
            var intent = switch (version) {
                case 1 -> BetRoomCodec.readSpin(in, false);
                case 2 -> BetRoomCodec.readVersionedSpin(in);
                case 3 -> BetRoomCodec.readParameterizedSpin(in);
                default -> throw new IllegalStateException("Sai định dạng biên nhận lượt chơi");
            };
            if (!row.actionId().equals(intent.actionId()) || !row.transferId().equals(intent.transferId())
                    || intent.userId() != cmd.userId() || intent.currency() != cmd.currency()
                    || intent.amount() != cmd.amount() || !intent.parametersHash().equals(cmd.parametersHash())) {
                throw new IllegalStateException("Sai chủ biên nhận lượt chơi");
            }
            return InstantRoom.spinReply(new BetLedger.Spin(intent, row.intentSeq(), 0, BetRoomCodec.readSpinOutcome(in)));
        });
    }

    static byte[] commandHash(long user, long expected, int command, byte[] payloadHash) {
        return hash(BetRoomCodec.write(out -> {
            out.writeLong(user);
            out.writeLong(expected);
            out.writeInt(command);
            out.write(payloadHash);
        }));
    }

    static CommandReply replayState(StoredReceipt row, long user, long expected, int command, byte[] payload,
                                    long version) {
        if (row.kind() != StateRoom.CHANGED || row.userId() != user
                || !MessageDigest.isEqual(row.inputHash(), commandHash(user, expected, command, hash(payload)))) {
            return new CommandReply(CommandStatus.MISMATCH, version, new byte[0]);
        }
        return new CommandReply(CommandStatus.COMMITTED, row.intentSeq(), row.reply());
    }
}
