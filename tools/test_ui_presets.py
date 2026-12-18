"""Source-contract guards for native UI integration; complements JVM and phone tests."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET
ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'app/src/com/rita/pdftool'
class PresetUiContracts(unittest.TestCase):
    def read(self, name): return (SRC / (name + '.java')).read_text(encoding='utf-8')
    def method(self, source, name):
        start = source.index(name + '(')
        start = source.index('{', start)
        depth = 1; end = start + 1
        while depth:
            if source[end] == '{': depth += 1
            if source[end] == '}': depth -= 1
            end += 1
        return source[start:end]
    def test_preset_panel_only_applies_one_preference(self):
        source = self.read('PresetPanel')
        self.assertEqual(re.findall(r'Prefs\.(\w+)\(', source), ['setUiPreset'])
        self.assertIn('if (selected) return;', source)
        self.assertIn('host.recreateAppearance()', source)
    def test_player_manual_lock_does_not_block_auto_next(self):
        source = self.read('VideoActivity')
        body = self.method(source[source.index('private void switchEpisode'):], 'switchEpisode')
        self.assertNotRegex(body, r'if\s*\([^)]*locked')
        self.assertIn('if (!locked) switchEpisode(previous, true)', source)
        self.assertIn('if (!locked) switchEpisode(next, true)', source)
    def test_episode_controls_share_factory_and_dimensions(self):
        source = self.read('VideoActivity')
        for name in ['previousButton','play','nextButton']:
            self.assertRegex(source, name + r' = key\(')
        self.assertIn('new TextView[]{previousButton, play, nextButton}', source)
        self.assertIn('if (landscape) lp.width = dp(60)', source)
        self.assertIn('dp(48), weighted ? 1f', source)
    def test_fullscreen_landscape_keeps_aspect(self):
        source = self.read('VideoActivity')
        self.assertIn('ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE', source)
        self.assertIn('w / (double) h > aspect', source)
        self.assertIn('FLAG_FULLSCREEN', source)
        self.assertIn('android:screenOrientation="sensorLandscape"', (ROOT/'app/AndroidManifest.xml').read_text(encoding='utf-8'))
    def test_boundaries_disable_not_wrap(self):
        source = self.read('VideoActivity')
        directory = self.read('VideoDirectory')
        self.assertIn('i > 0', directory)
        self.assertIn('i + 1 < files.size()', directory)
        self.assertIn('VideoDirectory.neighbors(', source)
        self.assertIn('!loadingNeighbors && previous != null', source)
        self.assertIn('!loadingNeighbors && next != null', source)
    def test_shell_reuses_records_and_authorized_indexes(self):
        source = self.read('WorkspaceView')
        self.assertIn('Prefs.splitPathList(raw[scope])', source)
        self.assertIn('ScanCache.load(', source)
        self.assertIn('Prefs.isExcluded(path, scope)', source)
        self.assertIn('appendRows(40)', source)
        self.assertNotIn('takePersistableUriPermission', source)
        self.assertNotIn('.clear().apply()', source)
    def test_home_video_artwork_uses_video_thumbnail_loader(self):
        source = self.read('WorkspaceView')
        resume = self.method(source[source.index('private void addResume'):], 'addResume')
        artwork = self.method(source[source.index('private FrameLayout artwork'):], 'artwork')
        self.assertIn('artwork(item,', resume)
        self.assertIn('box.addView(fallback,', artwork)
        self.assertRegex(artwork, r'if \(item\.video != null\)\s*\{[^}]*'
                                  r'VideoThumbnails\.bind\(image, item\.video\.uri, 0, videoSettings\.thumbnails\(\)\)')
        self.assertIn('else if (item.path != null', artwork)
        self.assertIn('ThumbLoader.load(item.path,', artwork)
    def test_home_video_action_respects_resume_setting(self):
        source = self.read('WorkspaceView')
        resume = self.method(source[source.index('private void addResume'):], 'addResume')
        self.assertIn('videoSettings.resume()', resume)
        self.assertIn('"从头播放 →"', resume)
    def test_end_relayout_only_notifies_at_final_position(self):
        source = self.read('NovelTextView')
        rebuild = self.method(source[source.index('private void rebuildLayout'):], 'rebuildLayout')
        self.assertIn('if (end) goToChapterEnd();\n        else seekDisplayChar(anchor, lineFraction);', rebuild)
    def test_reader_recovery_after_a_slow_open(self):
        source = self.read('NovelTextView')
        self.assertIn('layout.resumeOffset(pendingCharacter, pendingIllustration)', source)
        self.assertIn('anchor = pageAnchor(pendingPage, pendingRatio)', source)
        novel = self.read('NovelActivity')
        self.assertIn('if (loaded && view != null && view.pageCount() > 0', novel)
        self.assertIn('Prefs.addReadingSpan(start, sec)', novel)
        pdf = self.read('PdfActivity')
        self.assertNotIn('putStringArrayList(STATE_READ_ORDER', pdf)
        self.assertIn('ReadOrderStore.load(cache, dir, savedKey)', pdf)
        self.assertIn('comicDocument = pdfView.isComicEngine()', pdf)
    def test_disk_probe_respects_network_cooldown(self):
        source = self.read('AppUpdates')
        start = source.index('boolean network = userRequested || automaticCheckDue(host)')
        probe = source.index('GitHubUpdate.savedVersion(context)', start)
        guard = source.index('if (!network)', probe)
        fetch = source.index('GitHubUpdate.check(context)', guard)
        self.assertIn('return;', source[guard:fetch])
        self.assertIn('if (userRequested && host != null) check(false)', source[guard:fetch])
    def test_floating_navigation_reserves_measured_space(self):
        source = self.read('WorkspaceView')
        self.assertIn('nav.getHeight() + dp(18)', source)
        self.assertIn('clearance - Glass.navInsetPx(host)', source)
        pager = self.read('SwipePager')
        self.assertIn('height - getPaddingBottom()', pager)
        self.assertEqual(pager.count('pageHeight(getHeight())'), 2)
        self.assertIn('pageHeight(MeasureSpec.getSize(heightSpec))', pager)
    def test_video_uses_ready_session_for_controls_and_cover(self):
        player = self.read('VideoActivity')
        self.assertIn('episodeButton.setVisibility(!loadingNeighbors', player)
        self.assertIn('if (hasTrackChoices())', player)
        state = player[player.index('public void onState('):player.index('public void onEnd(')]
        self.assertIn('savePreviewFrame();', state)
        self.assertIn('if (!wantsPlay)', self.read('VideoPlayback'))
        picker = self.read('MainActivity')
        self.assertLess(picker.index('!VideoBackup.isVideo(app, uri, name)'), picker.index('VideoActivity.open(this, uri)'))
    def test_state_and_async_results_are_guarded(self):
        source = self.read('WorkspaceView')
        for name in ['destination','format','legacy','legacyTab','scroll','query','allRecent']:
            self.assertIn('workspace.'+name, source)
        self.assertIn('token != generation || detached', source)
        self.assertIn('target == scroll', source)
    def test_readers_follow_preset_without_replacing_paper(self):
        for name in ['PdfActivity', 'NovelActivity']:
            self.assertIn('ReaderTopBar.applySurface(', self.read(name))
        self.assertIn('Palette.cardBg(bar.getContext())', self.read('ReaderTopBar'))
        self.assertIn('Palette.primary(key.getContext())', self.read('ReaderBottomBar'))
        self.assertNotIn('#FFE2AE85', (ROOT/'app/res/layout/reader_bottom_bar.xml').read_text(encoding='utf-8'))
        self.assertIn('paper.background', self.read('NovelTextView'))
    def test_dialogs_blur_only_behind_the_panel(self):
        source = self.read('AppDialogs')
        self.assertIn('AppDialogs.builder(host)', self.read('SmartLibrary'))
        self.assertIn('preset.dialogColors(dark, false)', source)
        self.assertNotIn('LiquidGlass.Material.CLEAR', source)
        self.assertNotIn('setRenderEffect(', source)
        guard = source.index('Build.VERSION.SDK_INT < 31')
        for call in ('setBlurBehindRadius(', 'setBackgroundBlurRadius(',
                     'addCrossWindowBlurEnabledListener(', 'removeCrossWindowBlurEnabledListener('):
            self.assertGreater(source.index(call), guard)
        styles = ET.parse(ROOT / 'app/res/values/styles.xml')
        for suffix, minimum in [('', 0.4), ('.Dark', 0.5)]:
            theme = styles.find(f"style[@name='AppDialog{suffix}']")
            attrs = {item.get('name'): item.text for item in theme.findall('item')}
            self.assertEqual(attrs['android:windowIsTranslucent'], 'true')
            self.assertEqual(attrs['android:backgroundDimEnabled'], 'true')
            self.assertGreaterEqual(float(attrs['android:backgroundDimAmount']), minimum)
            glass = styles.find(f"style[@name='AppDialog.LiquidGlass{suffix}']")
            self.assertEqual(glass.get('parent'), theme.get('name'))
            self.assertIsNone(glass.find("item[@name='android:backgroundDimAmount']"))
    def test_all_dialog_windows_use_shared_frost(self):
        for path in SRC.glob('*.java'):
            source = path.read_text(encoding='utf-8')
            if path.stem != 'AppDialogs':
                self.assertNotRegex(source, r'new\s+(?:android\.app\.)?AlertDialog\.Builder\s*\(', path.name)
            if re.search(r'(?:extends|new)\s+(?:android\.app\.)?Dialog\b', source):
                self.assertIn('AppDialogs.styleViewer(', source, path.name)
                self.assertIn('R.style.AppViewer', source, path.name)
        shared = self.read('AppDialogs')
        for method in ('styleViewer', 'stylePanel'):
            body = self.method(shared[shared.index('void ' + method + '('):], method)
            self.assertIn('blurBehind(', body)
        self.assertNotIn('setDimAmount(', self.read('NovelStylePanel'))
        styles = ET.parse(ROOT / 'app/res/values/styles.xml')
        viewer = styles.find("style[@name='AppViewer']")
        self.assertEqual(viewer.find("item[@name='android:windowIsTranslucent']").text, 'true')
        self.assertEqual(viewer.find("item[@name='android:backgroundDimEnabled']").text, 'true')
        self.assertEqual(styles.find("style[@name='AppViewer.Image']").get('parent'), 'AppViewer')
        self.assertNotIn('frame.setBackgroundColor(', self.read('ReaderImageViewer'))
        self.assertNotIn('root.setBackgroundColor(', self.read('PageBrowser'))
    def test_inline_popups_use_opaque_frost(self):
        for name, targets in {
            'MainActivity': ['undoBar'],
            'VideoActivity': ['status', 'swipeHud', 'content'],
            'ReaderImageViewer': ['bar', 'status'],
            'PageBrowser': ['bar'],
            'PdfActivity': ['tv']
        }.items():
            for target in targets:
                self.assertIn(target + '.setBackground(AppDialogs.frost(', self.read(name), name)
        for name in ('PdfActivity', 'NovelActivity'):
            self.assertIn('AppDialogs.styleReaderLoading(', self.read(name))
        self.assertIn('setPopupBackgroundDrawable(AppDialogs.frost(', self.read('TxtEncodingDialog'))
        self.assertIn('preset.dialogColors(dark, false)', self.method(
            self.read('AppDialogs').split('static GradientDrawable ')[1], 'frost'))
    def test_dialogs_keep_transport_visible(self):
        source = self.read('VideoActivity')
        self.assertIn('openDialogs++', source)
        self.assertIn('openDialogs == 0', source)
        self.assertIn('Math.max(0, openDialogs - 1)', source)
    def test_original_motion_does_not_replace_control_semantics(self):
        self.assertNotIn('轻量交互动效', self.read('MoreView'))
        self.assertNotIn('interaction_motion', self.read('Prefs'))
        nav = self.read('WorkspaceNav')
        self.assertIn('setSelected(i == index)', nav)
        self.assertIn('!PageMotion.animatorsEnabled()', nav)
        self.assertNotIn('Prefs.', nav)
        self.assertIn('sheen.draw(canvas, bounds, radius,', nav)
        reader = self.read('ReaderFavorite')
        self.assertIn('if (added) pulse.play(); else pulse.stop();', reader)
        self.assertIn('changed && history.isFavorite(uri)', self.read('VideoActivity'))
        motion = self.read('PageMotion')
        self.assertIn('Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()', motion)
        self.assertIn('if (!animatorsEnabled() || !button.isAttachedToWindow()', motion)
        self.assertNotIn('Prefs.', motion)
        self.assertIn('overlay.remove(ring)', motion)
        self.assertNotIn('setOnTouchListener', motion)

    def test_sheen_reaches_controls_outside_main_navigation(self):
        workspace = self.read('WorkspaceView')
        self.assertIn('render(SelectionMotion.FORMAT);', workspace)
        self.assertIn('PageMotion.tapAfterLayout(chip, Palette.onPrimary(host));', workspace)
        self.assertIn('PageMotion.click(t, v -> action.run());', workspace)
        self.assertIn('PageMotion.click(label, v -> select.accept(index));', self.read('RecentShelfChrome'))
        self.assertIn('PageMotion.click(row, l);', self.read('MoreView'))
        self.assertIn('PageMotion.stagger(body, 0);', self.read('MoreView'))
        self.assertIn('PageMotion.click(key, Palette.primary(key.getContext()), action);', self.read('ReaderBottomBar'))
        for reader in ('PdfActivity', 'NovelActivity'):
            self.assertIn('ReaderBottomBar.click(findViewById(R.id.btn_next),', self.read(reader))
        self.assertIn('if (v != favorite) PageMotion.tap(v,', self.read('VideoActivity'))
        self.assertIn('PageMotion.click(go, actionInk, v -> open(item));', workspace)
        self.assertIn('PageMotion.click(tab, v ->', self.read('LibraryToolbar'))

    def test_home_opens_files_from_header(self):
        source = self.read('WorkspaceView')
        self.assertIn('headerButton(R.drawable.ic_import, "打开本地文件"', source)
        self.assertIn('else host.chooseLocalFile();', source)
        self.assertNotIn('importFloat', source)

    def test_novel_panel_uses_existing_reading_position(self):
        source = self.read('NovelStylePanel')
        self.assertIn('reader.previewStyle(anchor)', source)
        self.assertIn('else reader.applyPaper(paper);', source)
        self.assertIn('stylePanel.showInline(findViewById(R.id.reader_style_slot)', self.read('NovelActivity'))
        self.assertIn('Prefs.saveNovelBookStyle(path, draft())', source)

    def test_play_pulse_does_not_change_control_bounds(self):
        source = self.read('ControlPulse')
        self.assertIn('canvas.drawRoundRect(', source)
        self.assertNotIn('setTranslationY(', source)

    def test_auto_next_follows_sort_and_has_in_player_toggle(self):
        directory = self.read('VideoDirectory')
        self.assertIn('new VideoPrefs(context).sort()', directory)
        self.assertIn('compareVideos(', self.read('VideoShelf'))
        video = self.read('VideoActivity')
        self.assertIn('showMoreMenu(false)', video)
        self.assertIn('showMoreMenu(true)', video)
        self.assertIn('关闭播完自动下一集', video)
        self.assertIn('开启播完自动下一集', video)
        self.assertIn('关闭读完自动接下一卷', self.read('NovelActivity'))
        util = self.read('Util')
        self.assertIn('sortModeForScope(scope)', util)
        self.assertIn('siblingFromSnapshot(', self.read('PdfActivity'))

    def test_home_resume_hide_preserves_other_records(self):
        workspace = self.read('WorkspaceView')
        self.assertIn('actions.add("删除当前记录")', workspace)
        self.assertIn('resumePins.hide(pin, openedAt)', workspace)
        self.assertIn('host.showUndo("已从首页隐藏，其他位置记录保留"', workspace)
        self.assertIn('HomeResumePins.isHidden(', workspace)
        pins = self.read('HomeResumePins')
        self.assertIn('home_resume_hidden', pins)
        self.assertIn('lastOpened <= entry.hiddenAt', pins)

    def test_video_seek_uses_fast_keyframe_and_serial_tracking(self):
        playback = self.read('VideoPlayback')
        self.assertIn('MediaPlayer.SEEK_CLOSEST_SYNC', playback)
        self.assertNotIn('MediaPlayer.SEEK_CLOSEST)', playback)
        self.assertIn('player.setTime(seekTarget, true)', playback)
        self.assertIn('--file-caching=150', playback)
        self.assertIn('VideoSeek.settled(', playback)
        self.assertIn('drainQueuedSeek', playback)
        video = self.read('VideoActivity')
        self.assertIn('pendingSeekSerial = playback.seek(position)', video)
        self.assertIn('playbackState.seekSerial < pendingSeekSerial', video)

    def test_video_completion_prevents_replay_loop_on_error_and_switch(self):
        playback = self.read('VideoPlayback')
        self.assertIn('if (cancelled || ended) return;', playback)
        self.assertIn('VideoCompletion.reachedEnd(total, observed, rate)', playback)
        self.assertIn('if (cancelled || ended || !ready) return;', playback)
        video = self.read('VideoActivity')
        self.assertIn('VideoDirectory.adjacentInList(playlist, playing)', video)
        self.assertIn('!VideoHistory.same(uri, targetNext)', video)
        self.assertIn('boolean restart = foreground && !isFinishing() && !completed;', video)

    def test_home_loading_and_video_neighbors_avoid_stalls(self):
        directory = self.read('VideoDirectory')
        self.assertIn('HashSet<String> seen', directory)
        self.assertIn('VideoHistory.fastKey(child.uri)', directory)
        self.assertNotIn('for (Child existing : files)', directory)
        history = self.read('VideoHistory')
        self.assertIn('sameLocalPath(', history)
        self.assertIn('sameLeafOrRelative(', history)
        workspace = self.read('WorkspaceView')
        self.assertIn('catch (Throwable error)', workspace)
        self.assertIn('host.runOnUiThread(() -> {', workspace)

    def test_liquid_glass_preset_preserves_legacy_and_guards_api33(self):
        preset = self.read('UiPreset')
        for name in ('STUDIO', 'FOREST', 'GROVE', 'MIST',
                     'LIQUID_GLASS', 'LIQUID_ROSE', 'LIQUID_AURORA', 'LIQUID_LAVENDER', 'LIQUID_AMBER'):
            self.assertIn(name + '(', preset)
        shader = self.read('LiquidGlassShader')
        self.assertNotIn('import android.graphics.RuntimeShader', shader)
        self.assertNotIn('import android.graphics.RenderEffect', shader)
        self.assertIn('Build.VERSION.SDK_INT < 33', shader)
        self.assertIn('api-guard: 33', shader)
        glass = self.read('LiquidGlass')
        self.assertIn('boolean isAtRest()', glass)
        self.assertIn('AppDialogs.frost(', self.read('GlassPanel'))
        self.assertIn('LiquidGlass.Material.LENS', self.read('WorkspaceNav'))
        self.assertIn('palette.isLiquidGlass()', self.read('VideoActivity'))

if __name__ == '__main__': unittest.main(verbosity=2)
