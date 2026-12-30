"""Archive codec: every parquet this script writes is zstd, and objects
written by the older snappy version stay readable and mergeable."""

import pandas as pd
import pyarrow.parquet as pq

import archive_cold_storage as acs
from fakes import make_conn, run_table

FINAL_KEY = "rehearsal/positions/7/2025-03.parquet"


def codecs(path):
    meta = pq.ParquetFile(path).metadata
    return {meta.row_group(rg).column(col).compression
            for rg in range(meta.num_row_groups)
            for col in range(meta.num_columns)}


def test_write_parquet_is_zstd_and_round_trips(tmp_path):
    df = pd.DataFrame({
        "id": [1, 2],
        "fixtime": ["2025-03-01 00:00:00", "2025-03-02 00:00:00"],
        "address": [None, "1 Émile St"],
        "latitude": [43.65, -79.38],
    })
    path = str(tmp_path / "x.parquet")
    acs.write_parquet(df, path)
    assert codecs(path) == {"ZSTD"}
    pd.testing.assert_frame_equal(pd.read_parquet(path), df)


def test_merge_with_a_snappy_final_uploads_zstd(tmp_path, s3, monkeypatch):
    s3["final_exists"].add(FINAL_KEY)
    old = pd.DataFrame([{"id": 99, "deviceid": 7,
                         "fixtime": "2025-03-05 00:00:00"}])

    def download_snappy_final(cfg, key, local_path):
        old.to_parquet(local_path, engine="pyarrow", index=False,
                       compression="snappy")
        assert codecs(local_path) == {"SNAPPY"}
        return True

    uploaded = []
    fake_upload = acs.do_upload

    def inspect_upload(cfg, path, key):
        if ".parquet" in key:
            uploaded.append((codecs(path), sorted(pd.read_parquet(path)["id"])))
        return fake_upload(cfg, path, key)

    monkeypatch.setattr(acs, "download_key", download_snappy_final)
    monkeypatch.setattr(acs, "do_upload", inspect_upload)

    _total, failures = run_table(make_conn(), tmp_path, deleter=None)

    assert failures == 0
    assert uploaded == [({"ZSTD"}, [1, 2, 99])]
