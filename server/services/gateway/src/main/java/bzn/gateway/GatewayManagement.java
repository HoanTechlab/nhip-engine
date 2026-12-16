package bzn.gateway;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import java.nio.charset.StandardCharsets;

/** Điểm đọc vận hành trên listener loopback của gateway. */
final class GatewayManagement extends SimpleChannelInboundHandler<FullHttpRequest> {

    private final Gateway gateway;

    GatewayManagement(Gateway gateway) {
        this.gateway = gateway;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        String path = request.uri();
        if (!request.method().equals(HttpMethod.GET) || !("/readyz".equals(path) || "/metrics".equals(path))) {
            ctx.fireChannelRead(request.retain());
            return;
        }
        boolean ready = gateway.ready();
        boolean metrics = "/metrics".equals(path);
        String body = metrics ? metrics(ready) : ready ? "ready\n" : "unavailable\n";
        var status = ready || metrics ? HttpResponseStatus.OK : HttpResponseStatus.SERVICE_UNAVAILABLE;
        var bytes = Unpooled.copiedBuffer(body, StandardCharsets.UTF_8);
        var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, bytes);
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=utf-8");
        response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, bytes.readableBytes());
        response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }

    private String metrics(boolean ready) {
        var m = gateway.metrics();
        return "bzn_gateway_ready " + (ready ? 1 : 0)
                + "\nbzn_gateway_connections " + gateway.connectionCount()
                + "\nbzn_gateway_sessions " + gateway.sessionCount()
                + "\nbzn_gateway_commands_total " + m.commands.sum()
                + "\nbzn_gateway_replies_total " + m.replies.sum()
                + "\nbzn_gateway_request_timeouts_total " + m.requestTimeouts.sum()
                + "\nbzn_gateway_rate_limited_total " + m.rateLimited.sum()
                + "\nbzn_gateway_rate_abuse_closed_total " + m.rateAbuseClosed.sum()
                + "\nbzn_gateway_connections_rejected_total " + m.connectionsRejected.sum()
                + "\nbzn_gateway_sessions_rejected_total " + m.sessionsRejected.sum()
                + "\nbzn_gateway_resume_failed_total " + m.resumesFailed.sum()
                + "\nbzn_gateway_processing_p99_seconds " + m.total.quantileNanos(990) / 1_000_000_000.0 + "\n";
    }
}
