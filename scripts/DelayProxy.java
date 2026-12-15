import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 联机验收用的本地 TCP 中转：每条连接里服务端发来的第一段数据延迟送达；另可给两个方向的全部数据加固定的单程延迟，模拟远程服务器。
 * <p>
 * Forge 在启动直连时，FMLClientHandler 先发起连接、后初始化 playClientBlock；本机回环下服务端回应太快，客户端握手会撞上空指针自己断开。
 * <p>
 * 用法（Java 单文件启动）：java DelayProxy.java <监听端口> <服务端端口> <首包延迟毫秒> [单程延迟毫秒]
 */
public class DelayProxy {

    public static void main(String[] args) throws IOException {
        final int listen = Integer.parseInt(args[0]);
        final int target = Integer.parseInt(args[1]);
        final long delay = Long.parseLong(args[2]);
        final long latency = args.length > 3 ? Long.parseLong(args[3]) : 0;
        final InetAddress local = InetAddress.getByName("127.0.0.1");
        try (ServerSocket server = new ServerSocket(listen, 50, local)) {
            while (true) {
                final Socket client = server.accept();
                try {
                    final Socket upstream = new Socket(local, target);
                    client.setTcpNoDelay(true);
                    upstream.setTcpNoDelay(true);
                    pipe(client, upstream, latency, 0);
                    pipe(upstream, client, latency, delay);
                } catch (IOException e) {
                    client.close();
                }
            }
        }
    }

    private record Chunk(long due, byte[] data) {}

    /** 长度为 0 的块表示来源端已关闭。 */
    private static final byte[] EOF = new byte[0];

    /** 单向转发直到任一端关闭，随后关闭两端。读写分开，延迟只推后送达时间，不降低吞吐。 */
    private static void pipe(Socket from, Socket to, long latency, long firstDelay) {
        final BlockingQueue<Chunk> queue = new LinkedBlockingQueue<>();
        Thread.ofVirtual().start(() -> {
            final byte[] buffer = new byte[16384];
            long extra = firstDelay;
            try {
                for (int n; (n = from.getInputStream().read(buffer)) >= 0; extra = 0) {
                    queue.add(new Chunk(System.nanoTime() + (latency + extra) * 1_000_000, Arrays.copyOf(buffer, n)));
                }
            } catch (IOException e) {
                // 对端关闭，正常结束
            }
            queue.add(new Chunk(System.nanoTime() + latency * 1_000_000, EOF));
        });
        Thread.ofVirtual().start(() -> {
            try (from; to) {
                for (Chunk chunk; (chunk = queue.take()).data() != EOF;) {
                    final long wait = chunk.due() - System.nanoTime();
                    if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
                    to.getOutputStream().write(chunk.data());
                }
            } catch (IOException | InterruptedException e) {
                // 对端关闭，正常结束
            }
        });
    }
}
