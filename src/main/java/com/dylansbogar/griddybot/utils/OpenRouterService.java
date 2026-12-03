package com.dylansbogar.griddybot.utils;

import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

@Slf4j
@Service
public class OpenRouterService {
    private static final String API_URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final String API_KEY = System.getenv("OPENROUTER_API_KEY");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(45);
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    private String defaultModel = "@preset/brodeys-cringe";
    private String defaultContext = "(Please keep your response under 2000 characters)";

    public String getDefaultModel() { return defaultModel; }
    public void setDefaultModel(String defaultModel) { this.defaultModel = defaultModel; }

    private final GoogleSearchService googleSearchService;

    public OpenRouterService(GoogleSearchService googleSearchService) {
        this.googleSearchService = googleSearchService;
    }

    public String ask(ConversationHistory history) {
        return ask(history, defaultContext, defaultModel);
    }

    public String complete(String systemPrompt, String userPrompt, String model) throws Exception {
        return complete(systemPrompt, userPrompt, model, null);
    }

    public String complete(String systemPrompt, String userPrompt, String model, JSONObject provider) throws Exception {
        JSONArray messages = new JSONArray();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.put(new JSONObject()
                    .put("role", "system")
                    .put("content", systemPrompt));
        }
        messages.put(new JSONObject()
                .put("role", "user")
                .put("content", userPrompt));

        JSONObject response = callApi(messages, null, model, provider);
        JSONArray choices = response.optJSONArray("choices");
        if (choices == null || choices.isEmpty()) {
            throw new RuntimeException("OpenRouter returned no choices.");
        }
        JSONObject message = choices.getJSONObject(0).optJSONObject("message");
        if (message == null) {
            throw new RuntimeException("OpenRouter returned no message.");
        }
        return extractContent(message);
    }

    public String ask(ConversationHistory history, String context, String model) {
        try {
            JSONArray messages = new JSONArray();

            if (history.getSummary() != null && !history.getSummary().isEmpty()) {
                messages.put(new JSONObject()
                        .put("role", "system")
                        .put("content", "Previous conversation context: " + history.getSummary()));
            }

            List<JSONObject> historyMessages = history.getMessages();
            for (int i = 0; i < historyMessages.size(); i++) {
                JSONObject msg = historyMessages.get(i);
                if (i == historyMessages.size() - 1 && "user".equals(msg.getString("role"))) {
                    messages.put(new JSONObject()
                            .put("role", "user")
                            .put("content", msg.getString("content") + context));
                } else {
                    messages.put(msg);
                }
            }

            JSONArray tools = new JSONArray()
                    .put(new JSONObject()
                            .put("type", "function")
                            .put("function", new JSONObject()
                                    .put("name", "web_search")
                                    .put("description", "Search the web for current information.")
                                    .put("parameters", new JSONObject()
                                            .put("type", "object")
                                            .put("properties", new JSONObject()
                                                    .put("query", new JSONObject()
                                                            .put("type", "string")
                                                            .put("description", "The search query")))
                                            .put("required", new JSONArray().put("query")))));

            JSONObject firstResponse = callApi(messages, tools, model);
            JSONArray choices = firstResponse.getJSONArray("choices");
            JSONObject choice = choices.getJSONObject(0);
            JSONObject responseMessage = choice.getJSONObject("message");

            // If the model wants to call a tool, execute it and send results back
            if (responseMessage.has("tool_calls") && !responseMessage.isNull("tool_calls")) {
                JSONArray toolCalls = responseMessage.getJSONArray("tool_calls");
                messages.put(responseMessage);

                for (int i = 0; i < toolCalls.length(); i++) {
                    JSONObject toolCall = toolCalls.getJSONObject(i);
                    String toolCallId = toolCall.getString("id");
                    String query = toolCall.getJSONObject("function")
                            .getJSONObject("arguments") instanceof JSONObject
                            ? toolCall.getJSONObject("function").getJSONObject("arguments").getString("query")
                            : new JSONObject(toolCall.getJSONObject("function").getString("arguments")).getString("query");

                    String searchResults = googleSearchService.search(query);

                    messages.put(new JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", toolCallId)
                            .put("content", searchResults));
                }

                JSONObject finalResponse = callApi(messages, null, model);
                return extractContent(finalResponse.getJSONArray("choices")
                        .getJSONObject(0)
                        .getJSONObject("message"));
            }

            return extractContent(responseMessage);
        } catch (Exception e) {
            return "Seems I made a fucky wucky, please try again later.\n`" + e.getMessage() + "`";
        }
    }

    private String extractContent(JSONObject message) {
        String content = message.optString("content", null);
        if (content == null) {
            log.warn("OpenRouter returned null content in message: {}", message);
            throw new RuntimeException("OpenRouter returned an empty response.");
        }
        return content;
    }

    private JSONObject callApi(JSONArray messages, JSONArray tools, String modelId) throws Exception {
        return callApi(messages, tools, modelId, null);
    }

    private JSONObject callApi(JSONArray messages, JSONArray tools, String modelId, JSONObject provider) throws Exception {
        if (API_KEY == null || API_KEY.isBlank()) {
            throw new RuntimeException("OPENROUTER_API_KEY is not configured.");
        }

        JSONObject body = new JSONObject();
        body.put("model", modelId);
        body.put("messages", messages);
        if (tools != null) {
            body.put("tools", tools);
        }
        if (provider != null) {
            body.put("provider", provider);
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(API_URL))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + API_KEY)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        String responseBody = response.body() == null ? "" : response.body();

        JSONObject json;
        try {
            json = new JSONObject(responseBody);
        } catch (JSONException e) {
            log.warn("OpenRouter returned non-JSON body (HTTP {}): {}", status,
                    responseBody.substring(0, Math.min(300, responseBody.length())));
            throw new RuntimeException("OpenRouter returned HTTP " + status + ".");
        }

        if (json.has("error")) {
            JSONObject errorObj = json.optJSONObject("error");
            String errorMsg = errorObj != null ? errorObj.optString("message", "unknown error") : json.optString("error", "unknown error");
            throw new RuntimeException("OpenRouter error (HTTP " + status + "): " + errorMsg);
        }
        if (status < 200 || status >= 300) {
            throw new RuntimeException("OpenRouter returned HTTP " + status + ".");
        }
        return json;
    }
}
