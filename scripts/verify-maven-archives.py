"""Verify Maven release archives before publishing.

Pass the release version and the POM of each module being published. By default
the archives are read from each module's target directory. With --staging, use
<staging>/<artifactId>/ and additionally verify the standalone deployment POM.
"""

import argparse
from pathlib import Path
import sys
from xml.etree import ElementTree
from zipfile import BadZipFile, ZipFile


def verify_module(pom, version, staging):
    source = pom.read_bytes()
    project = ElementTree.fromstring(source)
    coordinates = {key: project.findtext("{*}" + key, "").strip() for key in ("groupId", "artifactId", "version")}
    for key in ("groupId", "version"):
        if not coordinates[key]:
            coordinates[key] = project.findtext(f"{{*}}parent/{{*}}{key}", "").strip()
    if not all(coordinates.values()) or coordinates["version"] != version:
        raise ValueError(f"{pom}: expected module coordinates at {version}")

    artifact = coordinates["artifactId"]
    name = f"{artifact}-{version}"
    directory = staging / artifact if staging else pom.parent / "target"
    if staging and (directory / (name + ".pom")).read_bytes() != source:
        raise ValueError(f"{name}: deployment POM differs from module POM")

    prefix = f"META-INF/maven/{coordinates['groupId']}/{artifact}/"
    for suffix in (".jar", "-sources.jar"):
        path = directory / (name + suffix)
        with ZipFile(path) as archive:
            names = archive.namelist()
            if any(names.count(prefix + file) != 1 for file in ("pom.xml", "pom.properties")):
                raise ValueError(f"{path}: missing or duplicate Maven descriptor")
            if archive.read(prefix + "pom.xml") != source:
                raise ValueError(f"{path}: embedded pom.xml differs from module POM")

            properties = {}
            for line in archive.read(prefix + "pom.properties").decode("iso-8859-1").splitlines():
                line = line.strip()
                if not line or line.startswith(("#", "!")):
                    continue
                key, sep, value = line.partition("=")
                if not sep or key in properties:
                    raise ValueError(f"{path}: invalid or duplicate Maven property")
                properties[key] = value
            if any(properties.get(key) != value for key, value in coordinates.items()):
                raise ValueError(f"{path}: embedded pom.properties has the wrong coordinates")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--staging", type=Path)
    parser.add_argument("poms", nargs="+", type=Path)
    args = parser.parse_args()
    try:
        for pom in args.poms:
            verify_module(pom, args.version, args.staging)
    except (BadZipFile, ElementTree.ParseError, OSError, ValueError) as error:
        sys.exit(str(error))
    print(f"Verified binary and sources Maven descriptors for {len(args.poms)} modules at {args.version}")


if __name__ == "__main__":
    main()
