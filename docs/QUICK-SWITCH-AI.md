# Switch AI quickly on Android

The bottom of the Meta AI screen now shows **Main AI:** and its current provider/model and whether it is on this phone or an online/server destination. Select the row, choose a configured AI, then confirm **Switch AI**. This changes where subsequent normal assistant questions go; no question or credentials are sent merely by selecting it.

- Download a supported model in existing AI settings before choosing **On this phone**. The picker only enables a ready local model. On-device text and explicitly requested still-image answers use the existing Gemma runtime and do not need an API key.
- Existing ChatGPT sign-ins, configured cloud providers (Claude, OpenAI, Gemini, Grok, OpenRouter, Groq and compatible servers), Muse and enabled configured agents appear using their saved provider/model settings when eligible. A Dot appears only if you have actually connected it through Visor's existing agent setup. An unavailable or unapproved option stays disabled; open AI settings to complete setup.
- Your provider keys/models are kept in the existing private provider slots. Choosing another AI does not ask you to re-enter them. A custom server's endpoint is kept with its slot. Paid priority previously enabled in normal settings is visibly marked; the switch does not turn it on.
- The picker controls the main question-answering provider, not independent Live AI, speech synthesis or custom wake-phrase integrations. Those are configured separately. On-phone mode still suppresses remote routes, and switching via this picker disables automatic offline fallback so there is no silent change of model.
- Switching starts a new Visor conversation scope, not a transfer of an old question, image or audio. A connected agent or Muse itself may retain its own server-side history. The old diary remains readable locally, but previously saved turns are not automatically used with the new route. Older records without a trustworthy route scope are excluded from new model context.

## Test checks

With a compatible Android phone and no need to re-pair the glasses for a handset-only test, configure two existing providers and a downloaded model. Switch between them and return: the active label and saved model must match, even after restarting Visor. Do not send an actual cloud question merely to verify the selector. To test real routing using synthetic non-sensitive questions, verify that a turn started before a switch does not appear at the newly selected provider and that a fresh local question works with mobile data and Wi-Fi off. Test the actual glasses microphone, photo, interrupted reply and Bluetooth continuity separately on hardware.

Do not uninstall an existing differently signed build to install a review APK. A successful Android build or Linux model test does not prove speech model availability or physical glasses behavior.
