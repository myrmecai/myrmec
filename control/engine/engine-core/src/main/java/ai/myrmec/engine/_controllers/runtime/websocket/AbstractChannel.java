package ai.myrmec.engine._controllers.runtime.websocket;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.fasterxml.jackson.databind.ObjectMapper;

import ai.myrmec.engine._protocol.HostProtocol;
import ai.myrmec.engine._protocol.HostProtocolEnvelope;
import ai.myrmec.engine._protocol.WebSocketMessage;
import ai.myrmec.engine._protocol.payload.ProtocolAckPayload;
import ai.myrmec.engine._protocol.payload.ProtocolErrorPayload;
import ai.myrmec.engine.harness.runtime.session.Session;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public abstract class AbstractChannel  extends TextWebSocketHandler{

	public static final String ATTR_HOST_INSTANCE_ID = "hostInstanceId";

	protected void sendError(WebSocketSession session, String correlationId, ProtocolErrorPayload errorPayload) {
		send(session,
				HostProtocolEnvelope.reply(HostProtocol.PROTOCOL_ERROR, correlationId, errorPayload, getObjectMapper()));
	}

	protected void sendError(WebSocketSession session, String correlationId, String code, String message,
			boolean retryable, String scope, Map<String, Object> details) {
		send(session, HostProtocolEnvelope.reply(HostProtocol.PROTOCOL_ERROR, correlationId,
				new ProtocolErrorPayload(code, message, retryable, correlationId, scope, details), getObjectMapper()));
	}

	protected void send(WebSocketSession session, HostProtocolEnvelope envelope) {
		try {
			String json = getObjectMapper().writeValueAsString(envelope);
			session.sendMessage(new TextMessage(json));
		} catch (IOException e) {
			log.warn("Failed sending host frame to session {}: {}", session.getId(), e.getMessage());
		}
	}


	/**
	 * §12.3: acknowledge a durable host→engine frame after its state is recorded.
	 */
	protected void acknowledge(WebSocketSession session, String messageId, UUID sessionId, long sequence) {
		send(session, HostProtocolEnvelope.reply(HostProtocol.PROTOCOL_ACK, messageId,
				new ProtocolAckPayload(messageId, 0, ProtocolAckPayload.STATUS_DURABLY_RECORDED), getObjectMapper()));
	}

	/**
	 * §12.3 with a decision/answer: acknowledges a frame that was sent with
	 * {@code expectedReply == REPLY}, carrying the {@code reply} value the
	 * sender awaits. {@code replyPayload} is omitted from the wire when null.
	 */
	protected void acknowledge(WebSocketSession session, String messageId, UUID sessionId, long sequence,
			Object replyPayload) {
		send(session, HostProtocolEnvelope.reply(HostProtocol.PROTOCOL_ACK, messageId,
				new ProtocolAckPayload(messageId, 0, ProtocolAckPayload.STATUS_DURABLY_RECORDED, replyPayload),
				getObjectMapper()));
	}

	protected abstract ObjectMapper getObjectMapper();
}