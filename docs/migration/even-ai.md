# Even AI session and microphone migration

The Rust SDK owns service 7 packet handling, wake lifetime, heartbeat scheduling, turn output and microphone capture. A wake received from the right lens starts a session. The dual-firmware bridge keeps the native Even AI page and streams left-lens microphone packets directly. Other G2 links open an EvenHub page and await the matching microphone enable response. Exit, disconnect and request timeouts clear their pending operations.

## SDK entry points

Call `action.ai.g2-even-ai-initialize` after the right lens becomes ready to apply the default voice-wake configuration once per connection generation. The optional `renode` argument also makes initialization send the orphan-session EXIT. The SDK identifies a native firmware wake by the bridge device ID `g2_r`.

`action.ai.g2-audio-start` and `action.ai.g2-audio-stop` share the controller used by `action.ai.g2-even-ai-audio-start` and `action.ai.g2-even-ai-audio-stop`. A timed utterance uses `action.ai.g2-even-ai-start-capture` with `durationMs` between 1 and 8,000. The window begins when the enable response arrives or immediately if the microphone is already armed. Cancellation and completion stop audio when the request opened the microphone. A firmware wake can supply recent PCM through the `capture-recent` action. Set `set-auto-capture` with `{"enable":true}` to capture VAD-delimited utterances and to detect speech followed by silence during a dual-firmware wake.

Read `even_ai_snapshot()` for session state and rate-limited microphone diagnostics. Read `even_ai_microphone_snapshot()` for exact counters and bounded raw and PCM history. Retrieve completed PCM16 mono audio at 16 kHz once with `take_even_ai_capture()`. The SDK clock comes from the caller's notification and tick timestamps. The platform decides whether to run speech recognition and supplies its own result to the existing answer action. SDK tests use known text and the checked-in LC3 fixtures.

The SDK correlates agent switches and history pages by session and request ID. Microphone responses must match the current EvenHub command and magic value. Register platform-owned records with `action.ai.g2-even-ai-set-local-history` to serve them on incoming history requests. Preserve 64-bit IDs when reading history JSON. Durable persistence, microphone permission prompts and inference belong to the platform.

## Verification boundary

The targeted Even AI run passed 18 tests. The combined SDK library and microphone regression run passed 118 library tests and three microphone tests. Two firmware-bundle library tests were ignored. The tests exercise SDK effects and notifications in process, including native LC3 decoding. The source test mapping lists declarations verified at that boundary. Tests that also assert platform state, provider calls, UI behavior or diagnostic logging still require platform evidence. That includes the end-to-end speech submission and skill view declarations. The SDK serializes LC3 decode and stop under the session lock. The original asynchronous decoder completion race has no equivalent interleaving inside that lock. The native decoder links directly with the SDK, so React Native's missing-module behavior has no equivalent initialization path. The bounded set of live SDK requests also makes the source test that reserves all 255 magic values inapplicable.

Real transport writes, firmware execution, platform speech providers, phone microphone permissions and UI adoption were outside this verification. The SDK exposes its state and capture methods to native callers. The example apps still own their displayed state and need to call the new APIs to adopt the shared capture and history policies.
