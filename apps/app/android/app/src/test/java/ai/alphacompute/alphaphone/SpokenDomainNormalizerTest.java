package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class SpokenDomainNormalizerTest {
    @Test
    public void rejoinsSplitSpokenDomains() {
        assertEquals("alphacompute.ai", SpokenDomainNormalizer.normalize("alphacompute. AI"));
        assertEquals("alphacompute.ai", SpokenDomainNormalizer.normalize("Alphacompute. AI"));
        assertEquals("alphacompute.ai.", SpokenDomainNormalizer.normalize("alphacompute. AI."));
        assertEquals(
            "Can you open alphacompute.ai in the browser, please?",
            SpokenDomainNormalizer.normalize("Can you open alphacompute. AI in the browser, please?")
        );
        assertEquals(
            "Can you open alphacompute.ai, please?",
            SpokenDomainNormalizer.normalize("Can you open alphacompute. AI, please?")
        );
        assertEquals("Go to alphacompute.ai", SpokenDomainNormalizer.normalize("Go to alphacompute. AI"));
        assertEquals("Visit example.com", SpokenDomainNormalizer.normalize("Visit example. com"));
        assertEquals("Open example.com", SpokenDomainNormalizer.normalize("Open example. Com"));
        assertEquals("Open example.com", SpokenDomainNormalizer.normalize("Open example. COM"));
        assertEquals("Check docs.github.io", SpokenDomainNormalizer.normalize("Check docs.github. io"));
        assertEquals("Open www.alphacompute.ai", SpokenDomainNormalizer.normalize("Open www. alphacompute. AI"));
        assertEquals("Open https://alphacompute.ai", SpokenDomainNormalizer.normalize("Open https://alphacompute. AI"));
        assertEquals("Email alice@alphacompute.ai", SpokenDomainNormalizer.normalize("Email alice@alphacompute. AI"));
        assertEquals("Visit bbc.co.uk", SpokenDomainNormalizer.normalize("Visit bbc. co. uk"));
        assertEquals("Open bbc.co.uk", SpokenDomainNormalizer.normalize("Open bbc. Co. UK"));
        assertEquals("Open alphacompute.ai/docs", SpokenDomainNormalizer.normalize("Open alphacompute. AI/docs"));
        assertEquals("Send Bob alphacompute.ai", SpokenDomainNormalizer.normalize("Send Bob alphacompute. AI"));
        assertEquals("Try alphacompute.ai", SpokenDomainNormalizer.normalize("Try alphacompute. ai"));
        assertEquals("Check site.dev", SpokenDomainNormalizer.normalize("Check site. dev"));
        assertEquals("Open x.com", SpokenDomainNormalizer.normalize("Open x. com"));
        assertEquals(
            "Compare example.com and alphacompute.ai",
            SpokenDomainNormalizer.normalize("Compare example. com and alphacompute. AI")
        );
    }

    @Test
    public void preservesNormalTwoSentenceProseAndAbbreviations() {
        String[] unchanged = new String[] {
            "",
            "Hello world",
            "I went home. A dog barked.",
            "Yes. It works.",
            "Good morning. AI is changing everything.",
            "I finished the report. AI helped me write it.",
            "We built Alpha. AI runs locally.",
            "Tell me about robotics. AI has improved a lot.",
            "I like robotics. AI and ML are cool.",
            "We study robotics. AI, ML, and math.",
            "Check the site. AI will summarize it.",
            "Open the door. AI is listening.",
            "Open Maps. AI, help me.",
            "Open Settings. AI, help me.",
            "Yes. AI.",
            "Hello. AI.",
            "Step 1. AI is ready.",
            "Release v1.2. AI works.",
            "U.S. AI policy",
            "Use a tool, e.g. app or web.",
            "Dr. AI is fictional.",
            "It works. In fact, yes.",
            "I tried. So what?",
            "Done. No problem.",
            "Nice. Fun times!",
            "We shipped. App crashed.",
            "Revenue rose. Net profit grew.",
            "I checked the docs. Org chart updated.",
            "Visit alphacompute.ai. It works.",
            "Visit https://alphacompute.ai. It works.",
            "Email alice@alphacompute.ai. In fact, send it now.",
            "See alphacompute.ai. AI is amazing.",
            "Open example.com. So fast!",
            "Open example.com. Me too.",
            "I used Node.js. It works.",
            "Open README.md. It explains setup.",
            "I like Node.js. AI rocks.",
            "alphacompute.\nAI",
            "alphacompute.ai",
        };
        for (String sample : unchanged) {
            assertEquals(sample, SpokenDomainNormalizer.normalize(sample));
        }
    }
}
