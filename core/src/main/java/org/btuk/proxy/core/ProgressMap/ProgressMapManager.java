package org.btuk.proxy.core.ProgressMap;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.btuk.network.lib.dto.DirectMessage;
import org.btuk.network.lib.dto.ProgressMapVerification;
import org.btuk.network.lib.utils.ChatUtils;
import org.btuk.proxy.core.chat.ChatManager;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.btuk.network.lib.enums.ChatChannels.GLOBAL;
import static org.btuk.proxy.core.utils.Constants.SERVER_SENDER;

public class ProgressMapManager {

    private final ChatManager chatManager;
    private final HttpClient httpClient;
    private final String baseLink;

    public ProgressMapManager(ChatManager chatManager) {
        this.chatManager = chatManager;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        baseLink = "https://progress.buildtheuk.org";
    }

    /**
     * Handles the incoming socket event asynchronously and notifies the player.
     */
    public void handleVerification(ProgressMapVerification event) {
        String uuid = event.getSender();

        //Work out the endpoint needed
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseLink + "verify?uuid=" + uuid))
                .GET()
                .timeout(Duration.ofSeconds(10))
                .build();
        httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenAccept(response -> {
                    if (response.statusCode() == 200) {
                        sendServerMessage(uuid, ChatUtils.success(baseLink + "login.html", "Account verified. Click here to login!"));
                    } else {
                        // API non-200 error response
                        sendServerMessage(uuid, ChatUtils.error("Verification failed (Server Error: " + response.statusCode() + ")."));
                    }
                })
                .exceptionally(throwable -> {
                    // 4. FAILURE: Network/Timeout error handling
                    sendServerMessage(uuid, ChatUtils.error("Network error while attempting to verify"));
                    return null;
                });
    }

    private void sendServerMessage(String recipientUuid, Component message) {
        chatManager.sendDirectMessage(new DirectMessage(
                GLOBAL.getChannelName(),
                recipientUuid,
                SERVER_SENDER,
                message,
                false
        ));
    }
}