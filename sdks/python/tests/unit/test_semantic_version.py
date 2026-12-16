import pytest

from opik import semantic_version


@pytest.mark.parametrize(
    "version, expected_str",
    [
        ("2.0.0b1", "2.0.0-b1"),
        ("3.6.0rc0", "3.6.0-rc0"),
        ("1.15.7a1", "1.15.7-a1"),
        ("1.15.7.dev20260727", "1.15.7-dev20260727"),
        ("1.0.0rc1.dev2", "1.0.0-rc1.dev2"),
        ("1.67.0.post1", "1.67.0+post1"),
        ("1.0.0.post1+cu121", "1.0.0+post1.cu121"),
    ],
)
def test_parse__pep440_version__parsed_with_its_release_core(version, expected_str):
    parsed = semantic_version.SemanticVersion.parse(version)

    assert str(parsed) == expected_str


@pytest.mark.parametrize(
    "version",
    ["1.104.0rc1", "1.104.0.dev3", "1.104.0.post1"],
)
def test_parse__pep440_version__compares_by_its_release_core(version):
    parsed = semantic_version.SemanticVersion.parse(version)

    assert parsed >= "1.52.15"
    assert parsed < "1.105.0"


@pytest.mark.parametrize(
    "version",
    ["1.2.3-rc.1", "1.2.3+build.5", "1.2.3"],
)
def test_parse__semver_version__unchanged(version):
    assert str(semantic_version.SemanticVersion.parse(version)) == version


@pytest.mark.parametrize(
    "version",
    ["garbage", "1.2.3rc1x", "1.2.3.4", "1.2b1"],
)
def test_parse__invalid_version__raises_value_error(version):
    with pytest.raises(ValueError):
        semantic_version.SemanticVersion.parse(version)


@pytest.mark.parametrize(
    "version, expected_str",
    [
        ("1!1.104.0rc1", "1.104.0-rc1+epoch1"),
        ("2!1.2.3", "1.2.3+epoch2"),
        ("1!1.15.7.dev20260727", "1.15.7-dev20260727+epoch1"),
        ("1!1.0.0.post1+cu121", "1.0.0+epoch1.post1.cu121"),
        ("0!1.2.3", "1.2.3"),
    ],
)
def test_parse__pep440_version_with_epoch__epoch_kept_as_build_metadata(
    version, expected_str
):
    parsed = semantic_version.SemanticVersion.parse(version)

    assert str(parsed) == expected_str
    assert str(semantic_version.SemanticVersion.parse(str(parsed))) == expected_str


def test_parse__pep440_version_with_epoch__compares_by_its_release_core():
    parsed = semantic_version.SemanticVersion.parse("1!1.104.0rc1")

    assert parsed >= "1.52.15"
    assert parsed < "1.105.0"
    assert parsed == "1.104.0"


@pytest.mark.parametrize(
    "version",
    ["!1.2.3", "1!", "a!1.2.3", "1!!1.2.3", "1!garbage"],
)
def test_parse__invalid_epoch__raises_value_error(version):
    with pytest.raises(ValueError, match="is not valid SemVer string"):
        semantic_version.SemanticVersion.parse(version)
