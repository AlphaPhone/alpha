// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
package ai.alphacompute.ipc;

/** Fixed public names only. Model labels, credentials and endpoint strings never cross this boundary. */
public enum HostedInference {
    CLOUD("cloud", "Alpha Cloud"),
    CEREBRAS("cerebras", "Cerebras"),
    OPENAI("openai", "OpenAI"),
    OPENROUTER("openrouter", "OpenRouter"),
    ANTHROPIC("anthropic", "Anthropic"),
    CUSTOM("custom", "Custom provider");

    public final String id;
    public final String label;

    HostedInference(String id, String label) {
        this.id = id;
        this.label = label;
    }

    public static HostedInference fromId(String id) {
        for (HostedInference provider : values()) {
            if (provider.id.equals(id)) return provider;
        }
        return null;
    }
}
