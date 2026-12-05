// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine._system.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Annotation to inject the current authenticated Agent Host's id (the HOST_JWT
 * subject, an {@code agent_hosts.id}) into controller methods.
 *
 * <p>Usage:</p>
 * <pre>
 * &#64;GetMapping
 * public ResponseEntity&lt;?&gt; download(&#64;CurrentAgentHost UUID hostId, ...) {
 *     // hostId is the durable agent_hosts.id from the HOST_JWT
 * }
 * </pre>
 *
 * <p>For authorization use the {@code sessionAccess} SpEL evaluator
 * ({@code @PreAuthorize("@sessionAccess.canServe(#sessionId, authentication)")}),
 * which performs the host-id → instance → session ownership hop.</p>
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface CurrentAgentHost {
}
