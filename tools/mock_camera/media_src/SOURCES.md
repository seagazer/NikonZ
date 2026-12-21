# 图片来源

`tools/mock_camera/media_src/` 下的 6 张源照片来自 Unsplash（遵循 [Unsplash License](https://unsplash.com/license)，可免费使用；本项目仅用于模拟相机演示与测试，未声称原创）。`prepare_media.py` 会把它们缩放/压缩为模拟相机媒体（JPEG、嵌入预览、缩略图与一份 NEF 结构 TIFF 头）。

| 文件 | 用途 | Unsplash 图片 ID / 链接 | 检索到的署名 |
|---|---|---|---|
| `lake.jpg` | `DSC_1001.JPG` | [photo-1506104489822-562ca25152fe](https://images.unsplash.com/photo-1506104489822-562ca25152fe) | sutpeng chan |
| `forest.jpg` | `DSC_1002.JPG` | [photo-1527954513726-611b208be16a](https://images.unsplash.com/photo-1527954513726-611b208be16a) | —（检索结果未署名） |
| `city.jpg` | `DSC_1003.JPG` | [photo-1500632907344-a073709b2448](https://images.unsplash.com/photo-1500632907344-a073709b2448) | leon h |
| `mountain.jpg` | `DSC_1004.NEF`（内嵌预览） | [photo-1505299916137-b69793a66907](https://images.unsplash.com/photo-1505299916137-b69793a66907) | erin tuckman |
| `street.jpg` | `DSC_1005.JPG` | [photo-1532621722049-ed883baf683a](https://images.unsplash.com/photo-1532621722049-ed883baf683a) | mana5280（合集） |
| `city2.jpg` | `DSC_1006.JPG`（尾部填充至 6.2 MB） | [photo-1484851050019-ca9daf7736fb](https://images.unsplash.com/photo-1484851050019-ca9daf7736fb) | kari piilola |

> 署名来自图片检索结果，若有出入以 Unsplash 原页面为准；如不希望某张图被使用，可直接替换同名文件后重新运行 `prepare_media.py`。
>
> `DSC_1004.NEF` 不是真实 RAW 文件：它是按本项目 `DirectPreviewParser` 所识别的 TIFF+MakerNote PreviewIFD 结构合成的演示文件（前部含真实预览 JPEG，其余为零填充），且 `DSC_1006.JPG` 在 EOI 后追加了零填充用于模拟大文件；两者仅用于测试协议与传输，不代表真实 NEF 内容。
