/*
 *  Copyright (c) 2011-2021 The original author or authors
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
package io.vertx.ext.mail.impl;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.pool.*;
import io.vertx.core.net.NetClient;
import io.vertx.ext.mail.MailConfig;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 *
 * SMTPEndPoint represents a pool of connections to a SMTP server.
 *
 * @author <a href="mailto: aoingl@gmail.com">Lin Gao</a>
 */
class SMTPEndPoint implements PoolConnector<SMTPConnection> {

  private static final TimeoutException ACQUIRE_TIMEOUT_EXCEPTION = new TimeoutException("Timeout waiting for connection") {
    @Override
    public synchronized Throwable fillInStackTrace() {
      return this;
    }
  };

  private final NetClient netClient;
  private final MailConfig config;
  private final ConnectionPool<SMTPConnection> pool;
  private final AtomicReference<SMTPEndPoint> endPoint;

  SMTPEndPoint(NetClient netClient, MailConfig config, AtomicReference<SMTPEndPoint> endPoint) {
    int maxSockets = config.getMaxPoolSize();
    this.config = config;
    this.netClient = netClient;
    this.pool = DefaultConnectionPool.builder(this)
      .withMaxSizes(new int[]{maxSockets})
      .withConnectionChecker(SMTPConnection::isValid)
      .build();
    this.endPoint = endPoint;
  }

  public Future<Lease<SMTPConnection>> requestConnection(ContextInternal ctx, long timeout) {
    ContextInternal eventLoopContext;
    if (ctx.isEventLoopContext()) {
      eventLoopContext = ctx;
    } else {
      eventLoopContext = ctx.owner().contextBuilder().withEventLoop(ctx.nettyEventLoop()).withWorkerPool(ctx.workerPool()).build();
    }
    Promise<Lease<SMTPConnection>> promise = eventLoopContext.promise();
    // The pool settles an acquisition exactly once: either it delivers the outcome to the promise,
    // or it times out the waiter and signals the listener
    PoolWaiter.Listener<SMTPConnection> listener = new PoolWaiter.Listener<SMTPConnection>() {
      @Override
      public void onDequeue(PoolWaiter<SMTPConnection> waiter, boolean timedOut) {
        if (timedOut) {
          promise.fail(ACQUIRE_TIMEOUT_EXCEPTION);
        }
      }
    };
    pool.acquire(eventLoopContext, listener, 0, timeout > 0 ? Duration.ofMillis(timeout) : null, promise);
    return promise.future();
  }

  void refresh() {
    pool.refresh();
  }

  private final AtomicInteger refCount = new AtomicInteger();

  @Override
  public Future<ConnectResult<SMTPConnection>> connect(ContextInternal context, Listener listener) {
    // NetClient binds the socket to the context that is current when connect() is invoked, and the
    // pool may invoke this method from any thread. Connecting from the context the SMTPConnection
    // will use keeps the socket handlers and the connection state on the same event loop.
    Promise<ConnectResult<SMTPConnection>> promise = context.promise();
    context.emit(v -> doConnect(context, listener).onComplete(promise));
    return promise.future();
  }

  private Future<ConnectResult<SMTPConnection>> doConnect(ContextInternal context, Listener listener) {
    return netClient.connect(config.getPort(), config.getHostname())
      .map(conn -> {
        refCount.incrementAndGet();
        SMTPConnection connection = new SMTPConnection(config, conn, context, v -> {
          if (refCount.decrementAndGet() == 0) {
            cleanup();
          }
          listener.onRemove();
        });
        return new ConnectResult<>(connection, 1, 0);
      });
  }

  Future<List<Future<SMTPConnection>>> doClose() {
    return Future.future(p -> pool.close(p));
  }

  public boolean isValid(SMTPConnection connection) {
    // The pool uses the connection checker predicate passed at build time instead
    throw new UnsupportedOperationException();
  }

  @Override
  public void close(SMTPConnection connection) {
    connection.quitCloseConnection();
  }

  int size() {
    return pool.size();
  }

  private void cleanup() {
    endPoint.set(null);
  }
}
