import 'package:flutter_test/flutter_test.dart';
import 'package:marco_movie/core/catpaw_host.dart';
import 'package:marco_movie/core/storage_service.dart';

// 网盘面板会在打开时同步本地配置。组件测试不读写宿主目录，可指定读取完成的时机。
void mockNetdiskSync({Future<Map<String, dynamic>>? pending}) {
  final original = CatPawHost.instance;
  CatPawHost.instance = _SyncHost(pending);
  addTearDown(() => CatPawHost.instance = original);
}

class _SyncHost extends CatPawHost {
  _SyncHost(this.pending);

  final Future<Map<String, dynamic>>? pending;

  @override
  Future<Map<String, dynamic>> readExternalPanCredentials() =>
      pending ?? Future.value({});

  @override
  Future<int> syncNetdiskConfigWithStorage(StorageService storage) async => 0;
}
