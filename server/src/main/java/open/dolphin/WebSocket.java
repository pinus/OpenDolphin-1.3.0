package open.dolphin;

import jakarta.annotation.Resource;
import jakarta.enterprise.concurrent.ManagedScheduledExecutorService;
import jakarta.inject.Inject;
import jakarta.websocket.*;
import jakarta.websocket.server.PathParam;
import jakarta.websocket.server.ServerEndpoint;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * WebSocket with authorization.
 *
 * @author pns
 */
@ServerEndpoint("/ws/{uid}/{password}")
public class WebSocket {
    // one session corresponds to one client
    private static final List<Session> sessions = new CopyOnWriteArrayList<>();
    // logger
    private final Logger logger = Logger.getLogger(WebSocket.class);

    @Resource
    private ManagedScheduledExecutorService scheduler;
    private static ScheduledFuture<?> heartbeatTask;

    /**
     * Websocket endpoints running in the Java EE platform must have full dependency injection support as described in the CDI specification.
     * Websocket implementations part of the Java EE platform are required to support field, method, and constructor injection using
     * the jakarta.inject.Inject annotation into all websocket endpoint classes, as well as the use of interceptors for these classes.
     */
    @Inject
    private SecurityFilter securityFilter;

    /**
     * 保持中の session の List を返す
     *
     * @return List of Session
     */
    public static List<Session> getSessions() {
        return Collections.unmodifiableList(sessions);
    }

    @OnOpen
    public void onOpen(Session session, @PathParam("uid") String userId, @PathParam("password") String password) {
        logger.infof("WebSocket opened: id = %s", session.getId());

        if (securityFilter.getValidUserModel(userId, password) == null) {
            closeSession(session, CloseReason.CloseCodes.CANNOT_ACCEPT, "Authentication error.");
            return;
        }
        //session.setMaxIdleTimeout(0);
        sessions.add(session);
        startHeartbeat();
    }

    @OnClose
    public void onClose(Session session, CloseReason reason) {
        logger.infof("WebSocket closed: id = %s, code = %d, reason = %s",
                session.getId(),
                reason.getCloseCode().getCode(),
                reason.getReasonPhrase());
        sessions.remove(session);
        stopHeartbeatIfIdle();
    }

    private void startHeartbeat() {
        synchronized (WebSocket.class) {
            if (heartbeatTask != null && !heartbeatTask.isCancelled() && !heartbeatTask.isDone()) {
                return;
            }

            heartbeatTask = scheduler.scheduleAtFixedRate(() -> {
                for (Session session : sessions) {
                    if (!session.isOpen()) {
                        sessions.remove(session);
                        continue;
                    }

                    try {
                        session.getAsyncRemote().sendPing(ByteBuffer.wrap(new byte[0]));
                    } catch (IOException e) {
                        try {
                            session.close(new CloseReason(
                                    CloseReason.CloseCodes.CLOSED_ABNORMALLY,
                                    "Heartbeat failed"
                            ));
                        } catch (IOException ignored) {
                        }
                    }
                }
                //logger.info("send a heartbeat");

                stopHeartbeatIfIdle();
            }, 5, 5, TimeUnit.MINUTES);
        }
    }

    private static void stopHeartbeatIfIdle() {
        synchronized (WebSocket.class) {
            if (!sessions.isEmpty()) {
                return;
            }

            if (heartbeatTask != null) {
                heartbeatTask.cancel(false);
                heartbeatTask = null;
            }
        }
    }

    @OnError
    public void onError(Session session, Throwable t) {
        closeSession(session, CloseReason.CloseCodes.CLOSED_ABNORMALLY, "Error " + t);
    }

    @OnMessage
    public void onMessage(String message) {
        logger.infof("WebSocket received message: %s", message);
    }

    private void closeSession(Session session, CloseReason.CloseCode code, String reasonPhrase) {
        try {
            CloseReason reason = new CloseReason(code, reasonPhrase);
            session.close(reason);
        } catch (IOException e) {
        }
    }
}
