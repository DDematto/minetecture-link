package app.minetecture.link.auth;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.DeviceCode;
import app.minetecture.link.api.MinetectureApi.TokenAnswer;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs the device-code sign-in from start to finish.
 *
 * <ol>
 *   <li>Asks the site for a code.</li>
 *   <li>The screen shows the code and the link page; the player approves it there.</li>
 *   <li>Checks every few seconds (the interval the site gives, slower if it says
 *       so) until the player answers or the code runs out after 10 minutes.</li>
 *   <li>Saves the tokens with {@link TokenStore}.</li>
 * </ol>
 *
 * <p>All the waiting happens off the game thread. The screen reads
 * {@link #state()} each frame; nothing here touches Minecraft.
 */
public final class DeviceLogin {

    /** Where the sign-in has got to. */
    public enum State { ASKING, WAITING, LINKED, DENIED, EXPIRED, FAILED, CANCELLED }

    private volatile State state = State.ASKING;
    private volatile DeviceCode code;
    private volatile String message = "";
    private volatile long intervalSeconds;
    private long deadlineMillis;

    private DeviceLogin() {
    }

    /** Starts a new sign-in. */
    public static DeviceLogin start() {
        DeviceLogin login = new DeviceLogin();
        MinetectureApi.requestDeviceCode().whenComplete((code, error) -> {
            if (login.state == State.CANCELLED) return;
            if (error != null) {
                login.fail(error);
                return;
            }
            login.code = code;
            login.intervalSeconds = Math.max(5, code.intervalSeconds());
            login.deadlineMillis = System.currentTimeMillis() + code.expiresInSeconds() * 1000L;
            login.state = State.WAITING;
            login.checkLater();
        });
        return login;
    }

    public State state() {
        return state;
    }

    /** The code and link page, once the site has sent them. Null while {@link State#ASKING}. */
    public DeviceCode code() {
        return code;
    }

    /** Why it failed, fit to show the player. Empty otherwise. */
    public String message() {
        return message;
    }

    /** Stops checking, when the player closes the screen. */
    public void cancel() {
        if (state == State.ASKING || state == State.WAITING) state = State.CANCELLED;
    }

    private void checkLater() {
        CompletableFuture.delayedExecutor(intervalSeconds, TimeUnit.SECONDS)
                .execute(this::check);
    }

    private void check() {
        if (state != State.WAITING) return;
        if (System.currentTimeMillis() > deadlineMillis) {
            state = State.EXPIRED;
            return;
        }
        MinetectureApi.checkDeviceCode(code.deviceCode()).whenComplete((answer, error) -> {
            if (state != State.WAITING) return;
            if (error != null) {
                // A dropped connection isn't the end: keep checking until the code runs out.
                checkLater();
                return;
            }
            handle(answer);
        });
    }

    private void handle(TokenAnswer answer) {
        if (answer.tokens() != null) {
            try {
                TokenStore.save(answer.tokens());
                state = State.LINKED;
            } catch (IOException e) {
                MinetectureLink.LOGGER.warn("Couldn't save the Minetecture link", e);
                message = "Linked, but the link couldn't be saved on this computer.";
                state = State.FAILED;
            }
            return;
        }
        switch (answer.error()) {
            case "authorization_pending" -> checkLater();
            case "slow_down" -> {
                intervalSeconds += 5;
                checkLater();
            }
            case "access_denied" -> state = State.DENIED;
            case "expired_token" -> state = State.EXPIRED;
            default -> {
                message = answer.message();
                state = State.FAILED;
            }
        }
    }

    private void fail(Throwable error) {
        Throwable cause = error.getCause() != null ? error.getCause() : error;
        message = cause instanceof MinetectureApi.ApiException
                ? cause.getMessage()
                : "Couldn't reach Minetecture. Check your connection and try again.";
        state = State.FAILED;
    }
}
