package bzn.wallet.pg;

import bzn.wallet.api.TxState;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Biên nhận đối chứng của bộ phát, độc lập với sổ đang đo. Mỗi giao dịch ghi một lần. */
final class DrillReceipts implements AutoCloseable {
    private final Path path;
    private final DataOutputStream out;
    private DataInputStream in;
    private long written;
    private long read;

    DrillReceipts(long scheduled) throws IOException {
        path = Files.createTempFile("wallet-check-", ".bin");
        try {
            if (Files.getFileStore(path).getUsableSpace() < scheduled * 17 + 64L * 1024 * 1024) {
                throw new IOException("Thiếu đĩa tạm cho đối soát ví");
            }
            out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)));
        } catch (IOException e) {
            Files.deleteIfExists(path);
            throw e;
        }
    }

    synchronized void add(UUID id, TxState state) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
        out.writeByte(state.code());
        written++;
    }

    long count() { return written; }

    List<Map.Entry<UUID, TxState>> next() throws IOException {
        if (in == null) {
            out.close();
            if (Files.size(path) != written * 17) throw new IOException("Sai độ dài biên nhận");
            in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)));
        }
        var rows = new ArrayList<Map.Entry<UUID, TxState>>();
        while (read < written && rows.size() < 20_000) {
            rows.add(Map.entry(new UUID(in.readLong(), in.readLong()), TxState.ofCode(in.readUnsignedByte())));
            read++;
        }
        return rows;
    }

    @Override public void close() throws IOException {
        try (out) {
            if (in != null) in.close();
        } finally {
            Files.deleteIfExists(path);
        }
    }
}
