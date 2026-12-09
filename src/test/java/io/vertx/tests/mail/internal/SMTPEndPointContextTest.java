/*
 *  Copyright (c) 2011-2026 The original author or authors
 *
 *  All rights reserved. This program and the accompanying materials
 *  are made available under the terms of the Eclipse Public License v1.0
 *  and Apache License v2.0 which accompanies this distribution.
 *
 *       The Eclipse Public License is available at
 *       http://www.eclipse.org/legal/epl-v10.html
 *
 *       The Apache License v2.0 is available at
 *       http://www.opensource.org/licenses/apache2.0.php
 *
 *  You may elect to redistribute this code under either of these licenses.
 */

package io.vertx.tests.mail.internal;

import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.mail.MailConfig;
import io.vertx.ext.mail.impl.SMTPConnection;
import io.vertx.ext.mail.impl.SMTPConnectionPool;
import io.vertx.ext.unit.Async;
import io.vertx.ext.unit.TestContext;
import io.vertx.ext.unit.junit.VertxUnitRunner;
import io.vertx.tests.mail.client.SMTPTestWiser;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * A connection and the socket it wraps must live on the same context.
 * <p>
 * {@link SMTPConnection} keeps its state in plain fields and mutates them both from the context it
 * was created with and from the socket handlers. If the two end up on different event loops those
 * fields are read and written without any happens-before, which shows up as lost command replies.
 */
@RunWith(VertxUnitRunner.class)
public class SMTPEndPointContextTest extends SMTPTestWiser {

  private final MailConfig config = configNoSSL();

  /**
   * The pool is asked for a connection from a thread that is not a Vert.x thread, so it has to pick
   * a context on its own.
   */
  @Test
  public void testConnectionAndSocketShareContextFromNonVertxThread(TestContext testContext) {
    SMTPConnectionPool pool = new SMTPConnectionPool(vertx, config);
    Async async = testContext.async();
    assertSameContext(testContext, pool, pool.getConnection("hostname"), async);
  }

  /**
   * The pool is asked for a connection from an event loop context.
   */
  @Test
  public void testConnectionAndSocketShareContextFromEventLoop(TestContext testContext) {
    SMTPConnectionPool pool = new SMTPConnectionPool(vertx, config);
    Async async = testContext.async();
    Context caller = vertx.getOrCreateContext();
    caller.runOnContext(v -> assertSameContext(testContext, pool, pool.getConnection("hostname"), async));
  }

  private void assertSameContext(TestContext testContext, SMTPConnectionPool pool, Future<SMTPConnection> future, Async async) {
    future.onComplete(testContext.asyncAssertSuccess(connection -> {
      Context connectionContext = connection.getContext();
      testContext.assertNotNull(connectionContext);
      // The future of a NetSocket write is always completed on the context the socket belongs to,
      // whichever context issued the write. Writing nothing is enough to observe it and leaves the
      // SMTP dialogue untouched.
      connection.getSocket().write(Buffer.buffer()).onComplete(testContext.asyncAssertSuccess(written -> {
        testContext.assertEquals(connectionContext, Vertx.currentContext(),
          "the socket does not belong to the context of the connection wrapping it");
        connection.returnToPool().onComplete(testContext.asyncAssertSuccess(returned ->
          pool.doClose().onComplete(testContext.asyncAssertSuccess(closed -> async.complete()))));
      }));
    }));
  }

}
