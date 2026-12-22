# Freefall Android

Native Kotlin Android port of the Freefall voice + screen agent architecture (`github.com/walidboulanouar/freefall`, MIT license).

## Highlights
- **Two-Model Split**: Fast Decider model for risk checks + Smart Planner model for multi-step UI reasoning.
- **Model-Agnostic BYOK**: Switch between Gemini API and OpenRouter in the dark in-app Settings screen (no hardcoded keys).
- **Hinglish Voice**: Android `SpeechRecognizer` with partial results (`en-IN` default) + instant local commands (`scroll down`, `neeche scroll`, `back`, `home`, `stop`, `ruko`).
- **Safety Gate**: Hard local rules + optional fast decider pause before payments, deletes, passwords, and send/submit actions.
- **GitHub Actions Build**: `.github/workflows/build-apk.yml` compiles `app-debug.apk` directly on GitHub with no PC required.
