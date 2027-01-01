//! HEIC photos. Chrome and Firefox cannot decode them, so an upload is kept as
//! a JPEG of the same picture: upright, in the same colours, without the EXIF.

use heic_rs::context::Context;
use heic_rs::{DecodeOptions, Nclx, PixelLayout};
use jpeg_encoder::{ColorType, Encoder};

use crate::issue_files::{ftyp_brands, AVIF_BRANDS};

/// A larger picture stays a file. Decoding takes about 7 bytes a pixel.
const MAX_PIXELS: u64 = 100_000_000;
const QUALITY: u8 = 90;

const STILL_BRANDS: [&[u8]; 5] = [b"heic", b"heix", b"heim", b"heis", b"mif1"];
/// As the major brand: a video or an image sequence, not a photo.
const SEQUENCE_BRANDS: [&[u8]; 3] = [b"hevc", b"hevx", b"msf1"];

/// Colour codes of H.273.
const BT709_AND_NEAR: [u16; 4] = [1, 2, 5, 6];
const DISPLAY_P3: u16 = 12;
const HDR_TRANSFERS: [u16; 2] = [16, 18];
/// Linear Display P3 to linear sRGB.
const P3_TO_SRGB: [[f32; 3]; 3] = [
    [1.224_940_1, -0.224_940_4, 0.0],
    [-0.042_056_9, 1.042_057_1, 0.0],
    [-0.019_637_6, -0.078_636_1, 1.098_273_6],
];
/// The NAL unit type of an HEVC sequence parameter set.
const SPS: u8 = 33;

pub(crate) type Failure = Box<dyn std::error::Error + Send + Sync>;

/// Whether the file starts like a HEIF photo. AVIF shares the `mif1` brand.
pub(crate) fn is_still(head: &[u8]) -> bool {
    let brands: Vec<&[u8]> = ftyp_brands(head).collect();
    let has = |set: &[&[u8]]| brands.iter().any(|brand| set.contains(brand));
    has(&STILL_BRANDS)
        && !has(&AVIF_BRANDS)
        && !brands
            .first()
            .is_some_and(|major| SEQUENCE_BRANDS.contains(major))
}

/// The JPEG of the primary picture. The same bytes give the same JPEG, so an
/// upload sent again with its key is recognised.
pub(crate) fn to_jpeg(file: &[u8]) -> Result<Vec<u8>, Failure> {
    let ctx = Context::open(file)?;
    let primary = ctx.meta.primary;
    let alpha = ctx.alpha_item(primary)?;
    // Before the decoder allocates anything.
    let mut pixels = coded_pixels(&ctx, primary)?;
    if let Some(alpha) = alpha {
        pixels = pixels.saturating_add(coded_pixels(&ctx, alpha)?);
    }
    if pixels > MAX_PIXELS {
        return Err(format!("{pixels} pixels to decode, over {MAX_PIXELS}").into());
    }
    let profile = ctx.declared_icc(primary)?;
    // A profile says what the colours are; without one a browser assumes sRGB.
    let is_p3 = profile.is_none() && is_bare_p3(ctx.declared_nclx(primary)?)?;

    let layout = match alpha {
        Some(_) => PixelLayout::Rgba8,
        None => PixelLayout::Rgb8,
    };
    let options = DecodeOptions::default()
        .with_layout(layout)
        .with_max_pixels(Some(MAX_PIXELS));
    let mut image = heic_rs::decode(file, &options)?;
    if alpha.is_some() {
        flatten_on_white(&mut image.data);
    }
    if is_p3 {
        p3_to_srgb(&mut image.data);
    }

    let (width, height) = (u16::try_from(image.width)?, u16::try_from(image.height)?);
    let mut jpeg = Vec::new();
    let mut encoder = Encoder::new(&mut jpeg, QUALITY);
    if let Some(profile) = profile {
        encoder.add_icc_profile(profile)?;
    }
    encoder.encode(&image.data, width, height, ColorType::Rgb)?;
    Ok(jpeg)
}

/// The pixels the decoder allocates for an item: each coded picture (the tiles
/// of a grid) at the size its own stream states, which the size the container
/// declares need not match.
fn coded_pixels(ctx: &Context<'_>, item: u32) -> Result<u64, Failure> {
    let pictures = match ctx.grid(item)? {
        Some((_, tiles)) => tiles,
        None => vec![item],
    };
    let mut pixels = 0u64;
    for picture in pictures {
        let props = ctx.props(picture)?;
        let config = props.hvcc.ok_or("a picture that is not HEVC")?;
        let largest = config
            .parameter_sets()
            .into_iter()
            .filter(|nal| nal.first().is_some_and(|b| (b >> 1) & 0x3F == SPS))
            .map(|nal| sps_pixels(nal).ok_or("a broken sequence parameter set"))
            .try_fold(None, |largest, size| size.map(|s| largest.max(Some(s))))?;
        pixels = pixels.saturating_add(largest.ok_or("no sequence parameter set")?);
    }
    Ok(pixels)
}

/// Width × height of an HEVC sequence parameter set before cropping (H.265,
/// 7.3.2.2). `heic_rs::hevc::probe` gives the cropped size, which can be far
/// smaller than what is allocated.
fn sps_pixels(nal: &[u8]) -> Option<u64> {
    let mut bits = Bits::of_payload(nal.get(2..)?);
    bits.read(4)?; // video parameter set id
    let sub_layers = bits.read(3)?;
    bits.read(1)?; // temporal id nesting
    bits.skip(96)?; // general profile, tier and level
    let mut sub_layer_bits = 0;
    for _ in 0..sub_layers {
        sub_layer_bits += 88 * bits.read(1)?; // its profile
        sub_layer_bits += 8 * bits.read(1)?; // its level
    }
    if sub_layers > 0 {
        bits.skip(2 * (8 - sub_layers))?;
    }
    bits.skip(sub_layer_bits)?;
    bits.exp_golomb()?; // sequence parameter set id
    if bits.exp_golomb()? == 3 {
        bits.skip(1)?; // separate colour planes
    }
    Some(bits.exp_golomb()?.saturating_mul(bits.exp_golomb()?))
}

struct Bits {
    bytes: Vec<u8>,
    at: u64,
}

impl Bits {
    /// A NAL unit's payload without the emulation prevention bytes (`00 00 03`).
    fn of_payload(payload: &[u8]) -> Bits {
        let mut bytes = Vec::with_capacity(payload.len());
        let mut zeros = 0;
        for &byte in payload {
            if zeros >= 2 && byte == 3 {
                zeros = 0;
                continue;
            }
            zeros = if byte == 0 { zeros + 1 } else { 0 };
            bytes.push(byte);
        }
        Bits { bytes, at: 0 }
    }

    fn read(&mut self, count: u64) -> Option<u64> {
        let mut value = 0;
        for _ in 0..count {
            let byte = self.bytes.get(usize::try_from(self.at / 8).ok()?)?;
            value = value << 1 | u64::from(byte >> (7 - self.at % 8) & 1);
            self.at += 1;
        }
        Some(value)
    }

    fn skip(&mut self, count: u64) -> Option<()> {
        self.at += count;
        Some(())
    }

    fn exp_golomb(&mut self) -> Option<u64> {
        let mut zeros = 0;
        while self.read(1)? == 0 {
            zeros += 1;
            if zeros > 32 {
                return None;
            }
        }
        Some((1 << zeros) - 1 + self.read(zeros)?)
    }
}

/// Whether the samples are Display P3 and need converting. An error for colours
/// this cannot show faithfully.
fn is_bare_p3(nclx: Option<Nclx>) -> Result<bool, Failure> {
    let Some(nclx) = nclx else {
        return Ok(false);
    };
    if HDR_TRANSFERS.contains(&nclx.transfer) {
        return Err("HDR without a colour profile".into());
    }
    match nclx.primaries {
        DISPLAY_P3 => Ok(true),
        known if BT709_AND_NEAR.contains(&known) => Ok(false),
        other => Err(format!("colour primaries {other} without a profile").into()),
    }
}

/// RGBA to RGB, in place, over a white page.
fn flatten_on_white(data: &mut Vec<u8>) {
    let pixels = data.len() / 4;
    for i in 0..pixels {
        let alpha = u32::from(data[i * 4 + 3]);
        for c in 0..3 {
            let colour = u32::from(data[i * 4 + c]);
            data[i * 3 + c] = ((colour * alpha + 255 * (255 - alpha) + 127) / 255) as u8;
        }
    }
    data.truncate(pixels * 3);
}

/// Both spaces use the sRGB curve; only the primaries differ.
fn p3_to_srgb(rgb: &mut [u8]) {
    let linear: [f32; 256] = std::array::from_fn(|v| {
        let v = v as f32 / 255.0;
        if v <= 0.040_45 {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).powf(2.4)
        }
    });
    let encode = |v: f32| {
        let v = v.clamp(0.0, 1.0);
        let v = if v <= 0.003_130_8 {
            v * 12.92
        } else {
            1.055 * v.powf(1.0 / 2.4) - 0.055
        };
        (v * 255.0).round() as u8
    };
    for pixel in rgb.as_chunks_mut::<3>().0 {
        let p3 = [0, 1, 2].map(|c| linear[usize::from(pixel[c])]);
        for (out, row) in pixel.iter_mut().zip(P3_TO_SRGB) {
            *out = encode(row[0] * p3[0] + row[1] * p3[1] + row[2] * p3[2]);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pixels(file: &[u8]) -> u64 {
        let ctx = Context::open(file).unwrap();
        coded_pixels(&ctx, ctx.meta.primary).unwrap()
    }

    /// The limit must hold against a file that lies about its size: what counts
    /// is what the decoder would allocate.
    #[test]
    fn the_pixels_counted_are_the_ones_the_stream_codes() {
        // 64×48, coded as 64×64 and cropped.
        let small = include_bytes!("../tests/fixtures/heic/halves.heic");
        assert_eq!(pixels(small), 64 * 64);
        // Six tiles of 64×64.
        let tiled = include_bytes!("../tests/fixtures/heic/grid.heic");
        assert_eq!(pixels(tiled), 6 * 64 * 64);

        let mut modest = include_bytes!("../tests/fixtures/heic/huge.heic").to_vec();
        let ispe = modest.windows(4).position(|w| w == b"ispe").unwrap();
        modest[ispe + 8..ispe + 16].copy_from_slice(&[0, 0, 0, 64, 0, 0, 0, 64]);
        assert_eq!(pixels(&modest), 10008 * 10000);
    }
}
