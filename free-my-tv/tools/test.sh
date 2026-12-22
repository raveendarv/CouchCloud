#!/usr/bin/env bash
# The fork's tests: the on-device scorer and the TMDB outbox, the Radarr and Jellyfin clients (plain Java, no Android: compiled with your JDK) and the profile builder
# (Python, stdlib unittest). Run before you push: tools/test.sh
set -euo pipefail
cd "$(dirname "$0")/.."
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
python3 -I tools/recs/tests/parity.py "$out"
"$JAVAC" -nowarn -d "$out" app/src/io/freemytv/Profile.java app/src/io/freemytv/Scorer.java app/src/io/freemytv/Outbox.java app/src/io/freemytv/Titles.java \
    app/src/io/freemytv/Releases.java app/src/io/freemytv/Radarr.java app/src/io/freemytv/Jellyfin.java app/src/io/freemytv/Downloads.java app/src/io/freemytv/Inbox.java app/src/io/freemytv/Rows.java app/src/io/freemytv/Genres.java \
    app/src/io/freemytv/ProfileBuilder.java app/src/io/freemytv/Layers.java app/src/io/freemytv/ProfileProcess.java app/src/io/freemytv/ProfileBuildPolicy.java app/src/io/freemytv/Related.java app/src/io/freemytv/Episodes.java \
    app/src/io/freemytv/Simkl.java app/src/io/freemytv/SimklState.java app/src/io/freemytv/SimklSync.java \
    tests/java/SimklTest.java tests/java/SimklStateTest.java tests/java/SimklSyncTest.java \
    app/src/io/freemytv/Household.java app/src/io/freemytv/Pin.java app/src/io/freemytv/Ages.java tests/java/HouseholdTest.java tests/java/AgesTest.java \
    app/src/io/freemytv/NewEpisodes.java app/src/io/freemytv/EpisodePlays.java tests/java/NewEpisodesTest.java tests/java/EpisodePlaysTest.java \
    app/src/io/freemytv/HomeNet.java app/src/io/freemytv/Qr.java app/src/io/freemytv/SetupServer.java app/src/io/freemytv/SetupPage.java \
    tests/java/ScorerTest.java tests/java/OutboxTest.java tests/java/TitlesTest.java tests/java/ReleasesTest.java tests/java/RadarrTest.java tests/java/JellyfinTest.java tests/java/DownloadsTest.java tests/java/InboxTest.java tests/java/RowsTest.java \
    tests/java/ProfileBuilderTest.java tests/java/LayersTest.java tests/java/ProfileProcessTest.java tests/java/ProfileBuildPolicyTest.java tests/java/RelatedTest.java tests/java/EpisodesTest.java \
    tests/java/HomeNetTest.java tests/java/QrTest.java tests/java/SetupServerTest.java \
    app/src/io/freemytv/FirstRun.java app/src/io/freemytv/Zones.java app/src/io/freemytv/Languages.java app/src/io/freemytv/Version.java tests/java/FirstRunTest.java
"$JAVA" -cp "$out" io.freemytv.ScorerTest
"$JAVA" -cp "$out" io.freemytv.OutboxTest
"$JAVA" -cp "$out" io.freemytv.TitlesTest
"$JAVA" -cp "$out" io.freemytv.ReleasesTest
"$JAVA" -cp "$out" io.freemytv.RadarrTest
"$JAVA" -cp "$out" io.freemytv.JellyfinTest
"$JAVA" -cp "$out" io.freemytv.DownloadsTest
"$JAVA" -cp "$out" io.freemytv.InboxTest
"$JAVA" -cp "$out" io.freemytv.RowsTest
"$JAVA" -cp "$out" io.freemytv.ProfileBuilderTest "$out"
"$JAVA" -cp "$out" io.freemytv.LayersTest
"$JAVA" -cp "$out" io.freemytv.ProfileProcessTest
"$JAVA" -cp "$out" io.freemytv.ProfileBuildPolicyTest
"$JAVA" -cp "$out" io.freemytv.RelatedTest
"$JAVA" -cp "$out" io.freemytv.EpisodesTest
"$JAVA" -cp "$out" io.freemytv.NewEpisodesTest
"$JAVA" -cp "$out" io.freemytv.EpisodePlaysTest
"$JAVA" -cp "$out" io.freemytv.HomeNetTest
"$JAVA" -cp "$out" io.freemytv.QrTest
"$JAVA" -cp "$out" io.freemytv.SetupServerTest
"$JAVA" -cp "$out" io.freemytv.FirstRunTest
"$JAVA" -cp "$out" io.freemytv.SimklStateTest
"$JAVA" -cp "$out" io.freemytv.SimklTest
"$JAVA" -cp "$out" io.freemytv.SimklSyncTest
"$JAVA" -cp "$out" io.freemytv.HouseholdTest
"$JAVA" -cp "$out" io.freemytv.AgesTest
python3 -I -m unittest discover -s tools/recs/tests -t tools/recs -p 'test_*.py'
