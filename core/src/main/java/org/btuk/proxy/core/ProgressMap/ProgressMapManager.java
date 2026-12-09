package org.btuk.proxy.core.ProgressMap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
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
    private final String key;

    public ProgressMapManager(ChatManager chatManager, String progressMapLink, String apiKey) {
        this.chatManager = chatManager;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        baseLink = progressMapLink;
        key = apiKey;
    }

    /**
     * Handles the incoming socket event asynchronously and notifies the player.
     */
    public void handleVerification(ProgressMapVerification event) {
        String uuid = event.getSender();
        Integer OTC = event.getCode();

        String json = """
                {
                    "uuid": "%s",
                    "OTC": %d
                }
                """.formatted(uuid,OTC);

        //Work out the endpoint needed
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseLink + "auth/verify_account"))
                .header("Content-Type","application/json")
                .header("X-API-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(Duration.ofSeconds(10))
                .build();
        httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenAccept(response -> {
                    JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
                    String message = body.has("Message") ? body.get("Message").getAsString() : "Unknown response";
                    if (response.statusCode() == 200) {//this should be clickable link!
                        String link = body.has("link") ? body.get("link").getAsString() : "";
                        if (!link.isEmpty()) {
                            sendClickableLink(uuid, baseLink + link, message);
                        }else{
                            sendServerMessage(uuid,ChatUtils.error(message));
                        }
                    } else {
                        // API non-200 error response
                        sendServerMessage(uuid, ChatUtils.error(message));
                    }
                })
                .exceptionally(throwable -> {
                    // 4. FAILURE: Network/Timeout error handling
                    sendServerMessage(uuid, ChatUtils.error("Network error while attempting to verify"));
                    return null;
                });
    }
    private void sendClickableLink(String recipient, String link,String message) {
        if (link == null) {
            return;
        }

        Component chatLink = ChatUtils.success(message);
        chatLink = chatLink.clickEvent(ClickEvent.openUrl(link));
        sendServerMessage(recipient,chatLink);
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