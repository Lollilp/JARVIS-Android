package com.desmond.gptwake;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.media.AudioManager;
import android.media.AudioTrack;
import java.io.ByteArrayInputStream;
import java.util.Collections;
import org.json.*;
import static com.desmond.gptwake.VoiceDiagnostics.Event.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=35)
public class TdInboxTest {
    @Test public void listAndPrivacy()throws Exception{
        JSONObject c=new JSONObject().put("@type","chat").put("id",9).put("type",new JSONObject().put("@type","chatTypePrivate").put("user_id",8)).put("has_protected_content",false).put("message_auto_delete_time",0);
        assertTrue(TdInbox.chatAllowed(c));c.put("has_protected_content",true);assertFalse(TdInbox.chatAllowed(c));
        c.put("has_protected_content",false).put("message_auto_delete_time",10);assertFalse(TdInbox.chatAllowed(c));
        JSONObject main=new JSONObject().put("@type","chatListMain"),archive=new JSONObject().put("@type","chatListArchive");
        JSONArray a=new JSONArray().put(new JSONObject().put("list",main).put("order","0")).put(new JSONObject().put("list",archive).put("order","12"));
        assertEquals(2,TdInbox.positions(a));
    }
    @Test public void regularOtherUserOnly()throws Exception{
        JSONObject u=new JSONObject().put("@type","user").put("id",8).put("have_access",true).put("type",new JSONObject().put("@type","userTypeRegular"));
        assertTrue(TdInbox.userAllowed(u,9));assertFalse(TdInbox.userAllowed(u,8));u.put("type",new JSONObject().put("@type","userTypeBot"));assertFalse(TdInbox.userAllowed(u,9));
    }
    @Test public void equivalentReportsDoNotInterruptAudio(){
        TdInbox.Row r=new TdInbox.Row(7,"Alex",2);
        TdInbox.Snapshot a=new TdInbox.Snapshot(java.util.Collections.singletonList(r),2,true,true,true);
        TdInbox.Snapshot b=new TdInbox.Snapshot(java.util.Collections.singletonList(new TdInbox.Row(7,"Alex",2)),2,true,true,true);
        assertTrue(TdInbox.sameReport(a,b));
        assertFalse(TdInbox.sameReport(a,new TdInbox.Snapshot(java.util.Collections.emptyList(),0,true,true,true)));
        assertFalse(TdInbox.sameReport(a,new TdInbox.Snapshot(b.rows,2,true,false,true)));
    }
    @Test public void speechUsesWholeCountsAndNoLetterFallback(){
        assertEquals("m6",TdInboxSpeech.countKey(6,false));
        assertEquals("c3",TdInboxSpeech.countKey(3,true));
        assertEquals("messages_over",TdInboxSpeech.countKey(101,false));
        assertEquals(TdInboxSpeech.key("александр"),TdInboxSpeech.firstNameKey("Александр Иванов"));
        assertNull(TdInboxSpeech.firstNameKey("A. Иванов"));
        assertNull(TdInboxSpeech.firstNameKey("123"));
    }

    @Test public void normalizesKnownNamesAndSpeechOnly() {
        assertEquals(TdInboxSpeech.key("фёдор"), TdInboxSpeech.firstNameKey("Федор, 📩"));
        assertEquals(TdInboxSpeech.key("ольга"), TdInboxSpeech.firstNameKey("Olga 🚀"));
        assertNull(TdInboxSpeech.firstNameKey("Olga@example.test"));
        assertNull(TdInboxSpeech.firstNameKey("D'Artagnan"));
        assertNull(TdInboxSpeech.firstNameKey("FooBar"));
        String source = "Смотри\u00a0Telegram. SMS и Wi-Fi 🙂 USB telegram.me";
        assertEquals("Смотри Телеграм. эс эм эс и вай фай 🙂 ю эс би telegram.me",
                SpeechNormalization.russianPlayback(source));
        assertTrue(source.contains("Telegram"));
    }

    @Test public void onlyANewerUnreadCountInTheSameVerifiedChatKeepsArrivalRelevant() {
        var signal = new TdInbox.Arrival(java.util.Map.of(10L, 2));
        var same = new TdInbox.Row(10, "Имя", 2);
        var unrelated = new TdInbox.Row(20, "Другое имя", 8);
        var newer = new TdInbox.Row(10, "Имя", 3);
        assertFalse(signal.relevant(new TdInbox.Snapshot(java.util.List.of(same, unrelated), 10, true, true, true)));
        assertFalse(signal.relevant(new TdInbox.Snapshot(java.util.List.of(newer), 3, false, false, true)));
        assertTrue(signal.relevant(new TdInbox.Snapshot(java.util.List.of(newer), 3, true, true, true)));
    }

    @Test public void arrivalAssetFailureIsTerminalWithoutAudio() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var context = playbackContext(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        when(context.getAssets().open("inbox-voice/arrival.pcm")).thenThrow(new java.io.FileNotFoundException());
        try (var construction = mockConstruction(AudioTrack.Builder.class)) {
            assertEquals(SOUND_ASSET_ERROR, TdInboxSpeech.arrival(context, () -> false, diagnostics.session()));
            assertTrue(construction.constructed().isEmpty());
        }
        assertEquals(1, diagnostics.snapshot().count(SOUND_ASSET_ERROR));
    }
    @Test public void reportWritesStaticPcmBeforePlayingAndFinishesOnce() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        Context context = playbackContext(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        var track = mock(AudioTrack.class);
        when(track.getState()).thenReturn(AudioTrack.STATE_NO_STATIC_DATA, AudioTrack.STATE_INITIALIZED);
        when(track.write(any(byte[].class), eq(0), anyInt())).thenAnswer(call -> call.getArgument(2));
        int assembledBytes = 8 + 22_050 * 2 / 10;
        when(track.getPlaybackHeadPosition()).thenReturn(assembledBytes / 2);
        try (var construction = audioTrackBuilder(track)) {
            var report = new TdInbox.Snapshot(Collections.emptyList(), 0, true, true, true);
            assertTrue(TdInboxSpeech.speak(context, report, () -> null, diagnostics.session()));
            assertEquals(1, construction.constructed().size());
        }
        var order = inOrder(track);
        order.verify(track).getState();
        order.verify(track).write(any(byte[].class), eq(0), eq(assembledBytes));
        order.verify(track).getState();
        order.verify(track).play();
        assertEquals("INBOX_SPOKEN", TdHandsFree.voiceDiagnostic());
        assertEquals(1, diagnostics.snapshot().count(SOUND_INBOX));
        assertEquals(1, diagnostics.snapshot().count(SOUND_STARTED));
        assertEquals(1, diagnostics.snapshot().count(SOUND_DONE));
    }

    @Test public void privateInterruptionEndsPlayingStatusAndReleasesTrack() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var context = playbackContext(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        var track = mock(AudioTrack.class);
        when(track.getState()).thenReturn(AudioTrack.STATE_NO_STATIC_DATA, AudioTrack.STATE_INITIALIZED);
        when(track.write(any(byte[].class), eq(0), anyInt())).thenAnswer(call -> call.getArgument(2));
        try (var ignored = audioTrackBuilder(track)) {
            var report = new TdInbox.Snapshot(Collections.emptyList(), 0, true, true, true);
            assertFalse(TdInboxSpeech.speak(context, report,
                    () -> "INBOX_PLAYING".equals(TdHandsFree.voiceDiagnostic()) ? SOUND_INTERRUPTED : null,
                    diagnostics.session()));
        }
        assertEquals("INBOX_INTERRUPTED", TdHandsFree.voiceDiagnostic());
        verify(track).stop();
        verify(track).release();
        assertEquals(1, diagnostics.snapshot().count(SOUND_INTERRUPTED));
        assertEquals(0, diagnostics.snapshot().count(SOUND_DONE));
    }

    @Test public void oldPlaybackCannotCompleteNewPlaybackWithSameLabel() {
        var old = TdHandsFree.voiceStatus("INBOX_PLAYING");
        var current = TdHandsFree.voiceStatus("INBOX_PLAYING");
        try {
            assertNull(TdHandsFree.updateVoiceStatus(old, "INBOX_INTERRUPTED"));
            assertEquals("INBOX_PLAYING", TdHandsFree.voiceDiagnostic());
            assertNotNull(TdHandsFree.updateVoiceStatus(current, "INBOX_SPOKEN"));
            assertEquals("INBOX_SPOKEN", TdHandsFree.voiceDiagnostic());
        } finally {
            TdHandsFree.voiceStatus("NONE");
        }
    }

    @Test public void changedReportAbortsBeforeAccessingAudio() {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var report = new TdInbox.Snapshot(Collections.emptyList(), 0, true, true, true);
        assertFalse(TdInboxSpeech.speak(null, report, () -> SOUND_REPORT_CHANGED, diagnostics.session()));
        assertEquals(1, diagnostics.snapshot().count(SOUND_REPORT_CHANGED));
        assertEquals(0, diagnostics.snapshot().count(SOUND_STARTED));
    }

    @Test public void deniedFocusFinishesWithoutStartingAudioTrack() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var report = new TdInbox.Snapshot(Collections.emptyList(), 0, true, true, true);
        var context = playbackContext(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
        try (var construction = mockConstruction(AudioTrack.Builder.class)) {
            assertFalse(TdInboxSpeech.speak(context, report, () -> null, diagnostics.session()));
            assertTrue(construction.constructed().isEmpty());
        }
        assertEquals(1, diagnostics.snapshot().count(SOUND_FOCUS_DENIED));
        assertEquals(0, diagnostics.snapshot().count(SOUND_STARTED));
    }

    private org.mockito.MockedConstruction<AudioTrack.Builder> audioTrackBuilder(AudioTrack track) {
        return mockConstruction(AudioTrack.Builder.class, (builder, call) -> {
            when(builder.setAudioAttributes(any())).thenReturn(builder);
            when(builder.setAudioFormat(any())).thenReturn(builder);
            when(builder.setBufferSizeInBytes(anyInt())).thenReturn(builder);
            when(builder.setTransferMode(AudioTrack.MODE_STATIC)).thenReturn(builder);
            when(builder.build()).thenReturn(track);
        });
    }

    private Context playbackContext(int focusResponse) throws Exception {
        Context context = mock(Context.class);
        SharedPreferences prefs = mock(SharedPreferences.class);
        when(context.getSharedPreferences("wake_feedback", Context.MODE_PRIVATE)).thenReturn(prefs);
        when(prefs.getBoolean("sound", true)).thenReturn(true);
        var audio = mock(AudioManager.class);
        var notifications = mock(NotificationManager.class);
        var assets = mock(AssetManager.class);
        when(context.getSystemService(AudioManager.class)).thenReturn(audio);
        when(context.getSystemService(NotificationManager.class)).thenReturn(notifications);
        when(context.getAssets()).thenReturn(assets);
        when(audio.getRingerMode()).thenReturn(AudioManager.RINGER_MODE_NORMAL);
        when(audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION)).thenReturn(1);
        when(audio.requestAudioFocus(any(android.media.AudioFocusRequest.class)))
                .thenReturn(focusResponse);
        when(notifications.getCurrentInterruptionFilter()).thenReturn(NotificationManager.INTERRUPTION_FILTER_ALL);
        when(assets.open(anyString())).thenAnswer(call -> new ByteArrayInputStream(new byte[4]));
        return context;
    }

    @Test public void safeName(){assertEquals("a b",TdInbox.name("a\nb"));assertEquals("w_430",TdInboxSpeech.key("а"));}
}
