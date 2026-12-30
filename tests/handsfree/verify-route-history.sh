#!/usr/bin/env bash
# Independent Linux JVM test of the actual Diary and route guard; no Android or glasses needed.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
d=${VISOR_BOUNDARY_WORKDIR:-$(mktemp -d)}
mkdir -p "$d"; cd "$d"
fetch() {
    local file=$1 url=$2 sha=$3
    if ! (test -f "$file" && printf '%s  %s\n' "$sha" "$file" | sha256sum -c --status); then
        curl --fail --location --silent --show-error --retry 1 --max-time 180 --output "$file.part" "$url"
        printf '%s  %s\n' "$sha" "$file.part" | sha256sum -c --status
        mv "$file.part" "$file"
    fi
}
maven=https://repo.maven.apache.org/maven2
fetch kotlin.zip https://github.com/JetBrains/kotlin/releases/download/v2.4.20/kotlin-compiler-2.4.20.zip 59e9ca74c7904ef2c122b12114937673ccce68de820a663f0ed66ccf8799e0b7
fetch json.jar "$maven/org/json/json/20250517/json-20250517.jar" 3ea61b2a06e31edf1c91134fe9106b0ebb16628be169f3db75bc7a2b06b45796
fetch coroutine.jar "$maven/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.11.0/kotlinx-coroutines-core-jvm-1.11.0.jar" d1d75aa01dffbb4d1c520e67e4c4e7f5f6174718e7cb4632412503f2f0e604fa
unzip -qo kotlin.zip
src="$root/core/assistant/src"
c="$src/commonMain/kotlin/com/macedonga/visor/core/assistant"
# Android uses these same Java File/LocalDate and org.json types. Substitute only platform glue;
# compile Diary, ToolAction, JSON helpers, route guard and tests without an Android driver.
cat > PlatformSlice.kt <<'KT'
package com.macedonga.visor.core.assistant
typealias File = java.io.File
typealias LocalDate = java.time.LocalDate
fun dayOf(x: Long): LocalDate = java.time.Instant.ofEpochMilli(x).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
fun parseDay(s: String): LocalDate = java.time.LocalDate.parse(s)
KT
printf 'package com.macedonga.visor.core.protocol\nfun currentTimeMillis()=System.currentTimeMillis()\n' > ProtocolSlice.kt
{ echo 'package com.macedonga.visor.core.assistant.mcp'; sed -n '/^data class ToolAction(/,/^}/p' "$c/mcp/Tools.kt"; } > ToolAction.kt
sed 's/^actual typealias /typealias /' "$src/androidMain/kotlin/com/macedonga/visor/core/assistant/Json.android.kt" > ReviewJson.kt
grep '^internal fun JSONArray.\(objects\|strings\)' "$c/Json.kt" >> ReviewJson.kt
{ echo 'package com.macedonga.visor.core.assistant'; grep '^const val ANSWER_\(TOO_LATE\|CUT_SHORT\)' "$c/Assistant.kt"; } > AnswerConstants.kt
sed '/^import kotlinx.coroutines.IO$/d' "$c/Diary.kt" > DiaryJvm.kt
./kotlinc/bin/kotlinc -jvm-target 21 -cp json.jar:coroutine.jar PlatformSlice.kt ProtocolSlice.kt ToolAction.kt ReviewJson.kt AnswerConstants.kt DiaryJvm.kt "$c/RouteBoundary.kt" "$root/tests/handsfree/LocalDiarySmoke.kt" -include-runtime -d diary.jar
java -cp diary.jar:json.jar:coroutine.jar com.macedonga.visor.core.assistant.LocalDiarySmokeKt
