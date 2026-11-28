package ai.myrmec.engine._system.exception;

import ai.myrmec.engine._protocol.payload.ProtocolErrorPayload;

public class ProtocolException extends Exception {
	private static final long serialVersionUID = 1154105486997668424L;
	
	private final ProtocolErrorPayload payload;
	public ProtocolException(ProtocolErrorPayload payload) {
		super(payload.message());
		this.payload = payload;
	}
	public ProtocolException(String message) {
		throw new RuntimeException("Use ProtocolException(ProtocolErrorPayload) instead of ProtocolException(String)");
	}

	public ProtocolException(String message, Throwable cause) {
		throw new RuntimeException("Use ProtocolException(ProtocolErrorPayload) instead of ProtocolException(String, Throwable)");
	}
	public ProtocolErrorPayload getPayload() {
		return payload;
	}

}
