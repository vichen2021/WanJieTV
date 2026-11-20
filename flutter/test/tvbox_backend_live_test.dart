import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:marco_movie/core/cms_client.dart';

// Opt-in real-host check. No mocks; the backend and local playback fixture must be running.
// flutter test test/tvbox_backend_live_test.dart --dart-define=TVBOX_SUBSCRIPTION_URL=http://127.0.0.1:19002/api/app/tvbox/wj-dev/config
void main() {
  const subscription = String.fromEnvironment('TVBOX_SUBSCRIPTION_URL');
  test(
      'published TVBox config supports browsing, search, detail and media ranges',
      () async {
    final transport = http.Client();
    addTearDown(transport.close);
    final client = CmsClient(client: transport);
    final resolved = await client.resolveConfigInput(urlInput: subscription);
    expect(resolved.config.sites, hasLength(1));
    expect(resolved.config.lives, hasLength(1));
    final site = resolved.config.sites.single;
    final (categories, home) = await client.fetchHome(site);
    expect(categories, isNotEmpty);
    expect(home.videos.single.title, contains('Sintel'));
    final category = await client.fetchCategory(site, categories.first.id, 1);
    expect(category.videos.single.id, home.videos.single.id);
    final search = await client.fetchSearch(site, 'Sintel');
    expect(search.videos.single.id, home.videos.single.id);
    final detail = await client.fetchDetail(site, home.videos.single);
    final episode = await client.resolveEpisodeForPlayback(
        site, detail.lines.single.episodes.single);
    expect(episode.isDirectPlayable, isTrue);
    final media = await transport
        .get(Uri.parse(episode.url), headers: {'Range': 'bytes=0-1023'});
    expect(media.statusCode, 206);
    expect(media.bodyBytes, hasLength(1024));
    expect(media.headers['content-type'], 'video/mp4');
    expect(String.fromCharCodes(media.bodyBytes.sublist(4, 8)), 'ftyp');
    final live =
        await transport.get(Uri.parse(resolved.config.lives.single.url));
    expect(live.body, contains('#EXTM3U'));
  },
      skip: subscription.isEmpty
          ? 'Set TVBOX_SUBSCRIPTION_URL to opt into real-host integration'
          : false);
}
