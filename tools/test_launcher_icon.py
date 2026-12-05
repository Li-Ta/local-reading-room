"""Launcher geometry, output consistency and compatibility regressions."""
import math
import unittest
import xml.etree.ElementTree as ET
from PIL import Image, ImageChops, ImageColor
import make_adaptive_icon as icon
from make_icons import DENSITIES

ANDROID='{http://schemas.android.com/apk/res/android}'
class LauncherIconTest(unittest.TestCase):
    def test_vector_outputs_match_generator(self):
        for name,expected in icon.xml_assets().items():
            self.assertEqual((icon.RES/'drawable'/name).read_text(encoding='utf-8'), expected, name)
    def test_canvas_dimensions(self):
        for text in icon.xml_assets().values():
            root=ET.fromstring(text)
            self.assertEqual(root.get(ANDROID+'viewportWidth'),'108')
            self.assertEqual(root.get(ANDROID+'viewportHeight'),'108')
            self.assertEqual(root.get(ANDROID+'width'),'108dp')
            self.assertEqual(root.get(ANDROID+'height'),'108dp')
    def test_entire_mark_inside_safe_circle(self):
        for _, path, holes in icon.FOREGROUND:
            for commands in (path, *holes):
                self.assertTrue(all(math.hypot(x-54,y-54)<icon.SAFE_RADIUS for x,y in icon.outline(commands)))
    def test_monochrome_uses_same_geometry_and_cutout(self):
        assets=icon.xml_assets()
        mono=ET.fromstring(assets['ic_launcher_monochrome.xml'])
        self.assertEqual(len(mono.findall('path')),1)
        path=mono.find('path')
        self.assertEqual(path.get(ANDROID+'fillType'),'evenOdd')
        self.assertEqual(path.get(ANDROID+'fillColor'),'#FFFFFF')
        self.assertEqual(path.get(ANDROID+'pathData'),
                         ' '.join(icon.path_data(part) for part in (icon.BOOK, *icon.WINDOW)))
        normal=icon.render_foreground(432).getchannel('A')
        themed=icon.render_foreground(432,True).getchannel('A')
        self.assertIsNone(ImageChops.difference(normal,themed).getbbox())
    def test_book_details_and_negative_space(self):
        mark = icon.render_foreground(432)
        for x, y in ((51.7, 50), (61.2, 50), (61.2, 80)):
            px, py = icon.book_point(x, y)
            self.assertEqual(mark.getpixel((round(px*4), round(py*4)))[3], 0)
        features = {'cover': (56.4, 50), 'binding': (35.7, 53),
                    'pages': (48, 70.7), 'bookmark': (61.2, 77)}
        for feature, (x, y) in features.items():
            px, py = icon.book_point(x, y)
            self.assertEqual(mark.getpixel((round(px*4), round(py*4))),
                             ImageColor.getcolor(icon.COLORS[feature], 'RGBA'), feature)
    def test_legacy_png_sizes_and_generation(self):
        for density,size in DENSITIES:
            with Image.open(icon.RES/('mipmap-'+density)/'ic_launcher.png') as png:
                self.assertEqual(png.size,(size,size))
                self.assertEqual(png.mode,'RGBA')
                expected=icon.render_adaptive(mask='legacy',size=size)
                self.assertTrue(all(channel.getbbox() is None for channel in ImageChops.difference(png,expected).split()),density)
                self.assertEqual(png.getpixel((0,0))[3],0)
                self.assertEqual(png.getpixel((size//2,size//2))[3],255)
    def test_adaptive_api_qualifiers(self):
        for version in (26,33):
            root=ET.parse(icon.RES/f'mipmap-anydpi-v{version}/ic_launcher.xml').getroot()
            self.assertEqual(root.tag,'adaptive-icon')
            self.assertEqual(root.find('background').get(ANDROID+'drawable'),'@drawable/ic_launcher_background')
            self.assertEqual(root.find('foreground').get(ANDROID+'drawable'),'@drawable/ic_launcher_foreground')
            self.assertEqual(root.find('monochrome') is not None,version==33)
    def test_background_full_bleed_and_opaque(self):
        bg=ET.fromstring(icon.xml_assets()['ic_launcher_background.xml']).find('path')
        self.assertEqual(bg.get(ANDROID+'pathData'),'M0,0H108V108H0Z')
        self.assertEqual(len(bg.get(ANDROID+'fillColor')),7)
        self.assertNotIn('shadow',icon.xml_assets()['ic_launcher_foreground.xml'])
    def test_mask_variants_keep_center_and_transparent_corners(self):
        for mask in ('squircle','circle','teardrop'):
            image=icon.render_adaptive(mask,size=72)
            self.assertEqual(image.getpixel((36,36))[3],255)
            self.assertEqual(image.getpixel((0,71))[3],0)
    def test_launcher_manifest_stays_stable(self):
        root=ET.parse(icon.ROOT/'app/AndroidManifest.xml').getroot()
        self.assertEqual(root.get('package'),'com.rita.pdftool')
        for name in ('icon','roundIcon'):
            self.assertEqual(root.find('application').get(ANDROID+name),'@mipmap/ic_launcher')

if __name__=='__main__':unittest.main(verbosity=2)
