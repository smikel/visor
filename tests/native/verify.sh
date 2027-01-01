#!/usr/bin/env bash
# Explicitly selected, Linux x86_64 CPU; JDK 25 (desktop binding), curl, unzip, sha256sum.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
d=${VISOR_NATIVE_WORKDIR:-$(mktemp -d)}
mkdir -p "$d/engine-cache"
d=$(cd "$d" && pwd)
cd "$d"
file() {
    local target=$1 url=$2 sha=$3
    if ! (test -f "$target" && printf '%s  %s\n' "$sha" "$target" | sha256sum -c --status); then
        curl --fail --location --silent --show-error --retry 2 --max-time 900 --output "$target.part" "$url"
        printf '%s  %s\n' "$sha" "$target.part" | sha256sum -c --status
        mv -f "$target.part" "$target"
    fi
}
maven=https://repo.maven.apache.org/maven2
file litertlm-jvm.jar https://dl.google.com/dl/android/maven2/com/google/ai/edge/litertlm/litertlm-jvm/0.20.1/litertlm-jvm-0.20.1.jar d2dd5873ccc3fa16ea61f5c328e5a7b85f08ab9201c51e9a9acee698b53aace7
file gson.jar "$maven/com/google/code/gson/gson/2.14.0/gson-2.14.0.jar" 2cbd119bf1961c28788310963dc80ba65f58cdeec1dd139c8bdb1240faa2c36f
file json.jar "$maven/org/json/json/20250517/json-20250517.jar" 3ea61b2a06e31edf1c91134fe9106b0ebb16628be169f3db75bc7a2b06b45796
file coroutine.jar "$maven/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.11.0/kotlinx-coroutines-core-jvm-1.11.0.jar" d1d75aa01dffbb4d1c520e67e4c4e7f5f6174718e7cb4632412503f2f0e604fa
file kotlin.zip https://github.com/JetBrains/kotlin/releases/download/v2.4.20/kotlin-compiler-2.4.20.zip 59e9ca74c7904ef2c122b12114937673ccce68de820a663f0ed66ccf8799e0b7
unzip -qo kotlin.zip -d kotlin24
core="$root/core/assistant/src"
k=com/macedonga/visor/core/assistant
# Android's JSON binding and the actual production array helper, compiled for desktop.
sed 's/^actual typealias /typealias /' "$core/androidMain/kotlin/$k/Json.android.kt" > ReviewJson.kt
grep '^internal fun JSONArray.objects' "$core/commonMain/kotlin/$k/Json.kt" >> ReviewJson.kt
cp='json.jar:litertlm-jvm.jar:gson.jar:coroutine.jar'
kotlin24/kotlinc/bin/kotlinc -jvm-target 21 -cp "$cp" ReviewJson.kt "$root/tests/native/NativeQuestionSmoke.kt" "$root/tests/travel/TravelRouteSmoke.kt" \
    "$core/commonMain/kotlin/$k/OnPhone.kt" "$core/commonMain/kotlin/$k/TravelAnswer.kt" "$core/androidMain/kotlin/$k/LiteModel.kt" "$core/androidMain/kotlin/$k/PhoneEngineSlot.kt" "$core/androidMain/kotlin/$k/VerifiedCheckpoint.kt" \
    "$root/app/src/main/kotlin/com/macedonga/visor/settings/PrivateQuestion.kt" -d route.jar
java -cp "$cp:route.jar:kotlin24/kotlinc/lib/kotlin-stdlib.jar" com.macedonga.visor.core.assistant.TravelRouteSmokeKt
if [[ ${1:-} == --compile-only ]]; then echo "Compiled production Kotlin question and model classes; no inference attempted."; exit 0; fi
# Use exactly the upstream-pinned release. Fail instead of testing stale/mismatched model metadata.
url=https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm
sha=3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415
grep -Fq "$url" "$core/androidMain/kotlin/$k/PhoneModels.kt"
grep -Fq "$sha" "$core/androidMain/kotlin/$k/PhoneModels.kt"
file gemma.litertlm "$url" "$sha"
test "$(wc -c < gemma.litertlm)" = 2481831936
args=("$d/gemma.litertlm" "$d/engine-cache")
if [[ ${1:-} == --both ]]; then
    url=https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/80a37bb066c198b9464c839124b8541c33d5463f/gemma-4-E4B-it.litertlm
    sha=5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d
    grep -Fq "$url" "$core/androidMain/kotlin/$k/PhoneModels.kt"
    grep -Fq "$sha" "$core/androidMain/kotlin/$k/PhoneModels.kt"
    file e4b.litertlm "$url" "$sha"
    test "$(wc -c < e4b.litertlm)" = 3486040064
    args+=("$d/e4b.litertlm")
fi
echo "Pinned checkpoint(s) verified; starting real text and image inference."
java --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true \
    -cp "$cp:route.jar:kotlin24/kotlinc/lib/kotlin-stdlib.jar:kotlin24/kotlinc/lib/kotlin-reflect.jar" \
    com.macedonga.visor.settings.NativeQuestionSmokeKt "${args[@]}"
