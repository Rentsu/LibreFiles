//! APK inspection: AndroidManifest.xml (AXML binary XML) parsing, ABI
//! discovery, signature entry discovery, and CRC integrity verification.
//!
//! Certificate X.509 parsing is done on the Java side (CertificateFactory);
//! this module provides everything derivable from the zip structure and the
//! compiled manifest itself.

use crate::error::{Error, Result};
use std::fs::File;
use std::io::Read;
use std::path::Path;

// ---------------- AXML parsing ----------------

const RES_XML_TYPE: u16 = 0x0003;
const RES_STRING_POOL_TYPE: u16 = 0x0001;
const RES_XML_RESOURCE_MAP_TYPE: u16 = 0x0180;
const RES_XML_START_ELEMENT_TYPE: u16 = 0x0102;
const RES_XML_END_ELEMENT_TYPE: u16 = 0x0103;

#[derive(Clone, Debug)]
pub struct AxmAttribute {
    pub namespace: String, // "" when none
    pub name: String,
    pub raw_value: String,
    /// Resolved string value when the typed value is a string.
    pub string_value: Option<String>,
    pub data_type: u8,
    pub data: i32,
    /// Formatted value for display.
    pub formatted: String,
}

#[derive(Clone, Debug)]
pub struct AxmElement {
    pub name: String,
    pub attributes: Vec<AxmAttribute>,
}

pub struct AxmDocument {
    pub elements: Vec<AxmElement>,
}

impl AxmDocument {
    pub fn find(&self, name: &str) -> Option<&AxmElement> {
        self.elements.iter().find(|e| e.name == name)
    }
    pub fn all(&self, name: &str) -> Vec<&AxmElement> {
        self.elements.iter().filter(|e| e.name == name).collect()
    }
    /// Attribute on a given element by name (any namespace).
    pub fn attr<'a>(&'a self, elem_name: &str, attr_name: &str) -> Option<&'a AxmAttribute> {
        self.find(elem_name)
            .and_then(|e| e.attributes.iter().find(|a| a.name == attr_name))
    }
}

struct Reader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Reader { data, pos: 0 }
    }
    fn u8(&mut self) -> Result<u8> {
        self.take(1).map(|s| s[0])
    }
    fn u16(&mut self) -> Result<u16> {
        self.take(2).map(|s| u16::from_le_bytes([s[0], s[1]]))
    }
    fn u32(&mut self) -> Result<u32> {
        self.take(4)
            .map(|s| u32::from_le_bytes([s[0], s[1], s[2], s[3]]))
    }
    fn i32(&mut self) -> Result<i32> {
        Ok(self.u32()? as i32)
    }
    fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        if self.pos + n > self.data.len() {
            return Err(Error::Format("AXML truncated".into()));
        }
        let s = &self.data[self.pos..self.pos + n];
        self.pos += n;
        Ok(s)
    }
    #[allow(dead_code)]
    fn skip(&mut self, n: usize) -> Result<()> {
        self.take(n).map(|_| ())
    }
}

/// Parse a compiled binary XML (AndroidManifest.xml / res/**/*.xml).
pub fn parse_axml(bytes: &[u8]) -> Result<AxmDocument> {
    let mut r = Reader::new(bytes);
    if r.u16()? != RES_XML_TYPE {
        return Err(Error::Format("not a compiled AXML document".into()));
    }
    let _header_size = r.u16()?;
    let file_size = r.u32()? as usize;
    if file_size > bytes.len() + 4 {
        return Err(Error::Format("AXML size field exceeds data".into()));
    }

    let mut strings: Vec<String> = Vec::new();
    let mut elements: Vec<AxmElement> = Vec::new();

    while r.pos < bytes.len() && r.pos < file_size {
        let chunk_type = r.u16()?;
        let header_size = r.u16()? as usize;
        let chunk_size = r.u32()? as usize;
        if chunk_size < 8 || r.pos + chunk_size - 8 > bytes.len() {
            return Err(Error::Format("AXML chunk overruns file".into()));
        }
        let chunk_start = r.pos; // first byte after the 8-byte header
        let body_end = chunk_start + chunk_size - 8;
        let mut sub = Reader::new(bytes);
        sub.pos = chunk_start;
        match chunk_type {
            RES_STRING_POOL_TYPE => {
                strings = parse_string_pool(&mut sub, header_size, chunk_start)?;
            }
            RES_XML_RESOURCE_MAP_TYPE => {
                // android: resource-id table; attribute names come from the
                // string pool so we don't need it.
            }
            RES_XML_START_ELEMENT_TYPE => {
                let elem = parse_start_element(&mut sub, &strings, chunk_start, body_end)?;
                elements.push(elem);
            }
            RES_XML_END_ELEMENT_TYPE => {
                // Flat collection — nesting is not needed for manifest facts.
            }
            _ => {}
        }
        r.pos = body_end;
        if chunk_size <= 8 {
            return Err(Error::Format("AXML zero-size chunk".into()));
        }
    }
    Ok(AxmDocument { elements })
}

/// `chunk_start`: absolute offset of the string-pool body (right after its
/// 8-byte chunk header). Strings offsets are relative to the chunk start
/// (header included), i.e. chunk_start - 8.
fn parse_string_pool(
    r: &mut Reader<'_>,
    header_size: usize,
    chunk_start: usize,
) -> Result<Vec<String>> {
    let chunk_abs = chunk_start - 8;
    let string_count = r.u32()? as usize;
    let _style_count = r.u32()? as usize;
    let flags = r.u32()?;
    let strings_start = r.u32()? as usize;
    let _styles_start = r.u32()?;
    let utf8_flag = flags & 0x100 != 0;

    // Sanity: offsets array lives at chunk_abs + header_size.
    let mut ro = Reader::new(r.data);
    ro.pos = chunk_abs + header_size;
    let mut offsets = Vec::with_capacity(string_count);
    for _ in 0..string_count {
        offsets.push(ro.u32()? as usize);
    }
    let mut out = Vec::with_capacity(string_count);
    for off in offsets {
        let abs = chunk_abs + strings_start + off;
        if abs >= r.data.len() {
            return Err(Error::Format("string pool offset out of range".into()));
        }
        let mut rs = Reader::new(r.data);
        rs.pos = abs;
        let s = if utf8_flag {
            let _char_len = read_len16(&mut rs)?;
            let byte_len = read_len16(&mut rs)? as usize;
            if rs.pos + byte_len > r.data.len() {
                return Err(Error::Format("string pool string overruns data".into()));
            }
            rs.take(byte_len)
                .map(|b| String::from_utf8_lossy(b).into_owned())?
        } else {
            let char_len = read_len16(&mut rs)? as usize;
            let mut units = Vec::with_capacity(char_len.min(4096));
            for _ in 0..char_len {
                units.push(rs.u16()?);
            }
            String::from_utf16_lossy(&units)
        };
        out.push(s);
    }
    Ok(out)
}

fn read_len16(r: &mut Reader<'_>) -> Result<u32> {
    let v = r.u16()? as u32;
    if v & 0x8000 != 0 {
        let v2 = r.u16()? as u32;
        Ok(((v & 0x7FFF) << 16) | v2)
    } else {
        Ok(v)
    }
}

fn parse_start_element(
    r: &mut Reader<'_>,
    strings: &[String],
    chunk_start: usize,
    body_end: usize,
) -> Result<AxmElement> {
    // Body layout after the 8-byte chunk header:
    // ResXMLTree_node: lineNumber u32, comment u32
    // ResXMLTree_attrExt: ns u32, name u32, attributeStart u16,
    //   attributeSize u16, attributeCount u16, idIndex u16, classIndex u16,
    //   styleIndex u16
    let _line = r.i32()?;
    let _comment = r.i32()?;
    let ns_idx = r.i32()?;
    let name_idx = r.i32()?;
    let attr_start = r.u16()? as usize;
    let attr_size = r.u16()? as usize;
    let attr_count = r.u16()? as usize;
    let _id_idx = r.u16()?;
    let _class_idx = r.u16()?;
    let _style_idx = r.u16()?;

    let name = string_at(strings, name_idx);
    let _namespace = if ns_idx >= 0 {
        string_at(strings, ns_idx)
    } else {
        String::new()
    };

    // attrStart is an offset from the start of attrExt, which begins 8 bytes
    // into the body (after line+comment).
    let attr_ext_abs = chunk_start + 8;
    let attrs_abs = attr_ext_abs + attr_start;
    let mut attrs = Vec::with_capacity(attr_count.min(64));
    for i in 0..attr_count {
        let abs = attrs_abs + i * attr_size;
        if abs + 20 > body_end {
            break;
        }
        let mut ar = Reader::new(r.data);
        ar.pos = abs;
        let ans = ar.i32()?;
        let aname = ar.i32()?;
        let raw = ar.i32()?;
        let _value_size = ar.u16()?;
        let _res0 = ar.u8()?;
        let dtype = ar.u8()?;
        let dvalue = ar.i32()?;

        let a_name = string_at(strings, aname);
        let a_ns = if ans >= 0 {
            string_at(strings, ans)
        } else {
            String::new()
        };
        let raw_value = if raw >= 0 {
            string_at(strings, raw)
        } else {
            String::new()
        };
        let string_value = if dtype == 0x03 {
            Some(string_at(strings, dvalue))
        } else {
            None
        };
        let formatted = format_value(dtype, dvalue, &raw_value, &string_value);
        attrs.push(AxmAttribute {
            namespace: a_ns,
            name: a_name,
            raw_value,
            string_value,
            data_type: dtype,
            data: dvalue,
            formatted,
        });
    }
    Ok(AxmElement {
        name,
        attributes: attrs,
    })
}

fn string_at(strings: &[String], idx: i32) -> String {
    if idx >= 0 && (idx as usize) < strings.len() {
        strings[idx as usize].clone()
    } else {
        String::new()
    }
}

fn format_value(dtype: u8, data: i32, raw: &str, string_val: &Option<String>) -> String {
    match dtype {
        0x03 => string_val.clone().unwrap_or_default(),
        0x10 => data.to_string(),
        0x11 => format!("0x{:08X}", data as u32),
        0x12 => {
            if data != 0 {
                "true".into()
            } else {
                "false".into()
            }
        }
        0x01 => format!("@0x{:08X}", data as u32),
        0x04 => format!("{}", f32::from_bits(data as u32)),
        0x05 => format_dim(data),
        0x06 => format!("{}%", data / 1000),
        _ => {
            if !raw.is_empty() {
                raw.to_string()
            } else if data == -1 {
                String::new()
            } else {
                format!("?0x{:08X}", data as u32)
            }
        }
    }
}

fn format_dim(data: i32) -> String {
    const UNITS: [&str; 6] = ["px", "dip", "sp", "pt", "in", "mm"];
    let mantissa = ((data as u32 & 0xFFFF_FF00) >> 8) as i32;
    let unit = ((data & 0xFF) as usize).min(UNITS.len() - 1);
    // TypedValue.COMPLEX_UNIT_DIP etc; mantissa is fixed point 1/256.
    format!("{:.2}{}", mantissa as f64 / 256.0, UNITS[unit])
}

// ---------------- APK-level facts ----------------

#[derive(Clone, Debug, Default)]
pub struct ManifestInfo {
    pub package: String,
    pub version_code: String,
    pub version_name: String,
    pub compile_sdk: String,
    pub min_sdk: String,
    pub target_sdk: String,
    pub label: String,
    pub icon: String,
    pub permissions: Vec<String>,
    pub features: Vec<String>,
    pub activities: Vec<String>,
    pub services: Vec<String>,
    pub receivers: Vec<String>,
    pub providers: Vec<String>,
    pub debuggable: bool,
    pub allow_backup: bool,
    pub uses_cleartext_traffic: Option<bool>,
}

pub fn manifest(bytes: &[u8]) -> Result<ManifestInfo> {
    let doc = parse_axml(bytes)?;
    let mut info = ManifestInfo::default();
    let manifest_elem = doc
        .find("manifest")
        .ok_or_else(|| Error::Format("no <manifest> element".into()))?;
    let attr_of = |e: &AxmElement, name: &str| -> String {
        e.attributes
            .iter()
            .find(|a| a.name == name)
            .map(|a| a.formatted.clone())
            .unwrap_or_default()
    };
    info.package = attr_of(manifest_elem, "package");
    info.version_code = attr_of(manifest_elem, "versionCode");
    info.version_name = attr_of(manifest_elem, "versionName");

    if let Some(uses_sdk) = doc.find("uses-sdk") {
        info.min_sdk = attr_of(uses_sdk, "minSdkVersion");
        info.target_sdk = attr_of(uses_sdk, "targetSdkVersion");
    }
    if let Some(uses_sdk_meta) = doc.all("uses-sdk").first() {
        let _ = uses_sdk_meta;
    }
    // compileSdkVersion appears as android:compileSdkVersion attr on manifest
    // in newer build tools.
    info.compile_sdk = attr_of(manifest_elem, "compileSdkVersion");

    if let Some(app) = doc.find("application") {
        info.label = attr_of(app, "label");
        info.icon = attr_of(app, "icon");
        info.debuggable = attr_of(app, "debuggable") == "true";
        info.allow_backup = attr_of(app, "allowBackup") == "true";
        if let Some(ct) = app
            .attributes
            .iter()
            .find(|a| a.name == "usesCleartextTraffic")
        {
            info.uses_cleartext_traffic = Some(ct.formatted == "true");
        }
        for e in &doc.elements {
            match e.name.as_str() {
                "uses-permission" => {
                    if let Some(p) = e.attributes.iter().find(|a| a.name == "name") {
                        info.permissions.push(p.formatted.clone());
                    }
                }
                "uses-feature" => {
                    if let Some(p) = e.attributes.iter().find(|a| a.name == "name") {
                        info.features.push(p.formatted.clone());
                    }
                }
                _ => {}
            }
        }
    }
    // Components: elements inside <application> — collect by tag name.
    for e in &doc.elements {
        let name_attr = e
            .attributes
            .iter()
            .find(|a| a.name == "name")
            .map(|a| a.formatted.clone());
        match e.name.as_str() {
            "activity" | "activity-alias" => {
                if let Some(n) = name_attr {
                    info.activities.push(n);
                }
            }
            "service" => {
                if let Some(n) = name_attr {
                    info.services.push(n);
                }
            }
            "receiver" => {
                if let Some(n) = name_attr {
                    info.receivers.push(n);
                }
            }
            "provider" => {
                if let Some(n) = name_attr {
                    info.providers.push(n);
                }
            }
            _ => {}
        }
    }
    Ok(info)
}

/// Read a file fully (bounded to `max_bytes`).
pub fn read_bounded(path: &Path, max_bytes: usize) -> Result<Vec<u8>> {
    let meta = std::fs::metadata(path).map_err(|e| {
        if e.kind() == std::io::ErrorKind::NotFound {
            Error::NotFound(path.to_path_buf())
        } else {
            Error::io(e, path)
        }
    })?;
    if meta.len() > max_bytes as u64 {
        return Err(Error::Invalid(format!(
            "file too large: {} (limit {} bytes)",
            path.display(),
            max_bytes
        )));
    }
    let mut buf = Vec::with_capacity(meta.len() as usize);
    File::open(path)
        .and_then(|mut f| f.read_to_end(&mut buf))
        .map_err(|e| Error::io(e, path))?;
    Ok(buf)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reader_bounds_checked() {
        let mut r = Reader::new(&[1, 2, 3]);
        assert!(r.u32().is_err());
    }

    #[test]
    fn format_dim_and_bool() {
        assert_eq!(format_value(0x12, -1, "", &None), "true");
        assert_eq!(format_value(0x12, 0, "", &None), "false");
        assert_eq!(format_value(0x10, 300, "", &None), "300");
        assert_eq!(format_value(0x01, 0x7f010000, "", &None), "@0x7F010000");
    }
}
