"""Tests for the default of USE_HUB_KERNELS in the hybrid server.

Transformers 5.25 and later read this variable when a model loads. Unset means
on: on a GPU, the load then downloads code from a second repository, and fails
offline.
"""

import os
import subprocess
import sys

import pytest


@pytest.mark.parametrize(
    ("user_value", "expected"),
    [(None, "NO"), ("YES", "YES")],
)
def test_hub_kernels_are_off_unless_the_user_turns_them_on(user_value, expected):
    # A new interpreter: this process imported the server already.
    env = {k: v for k, v in os.environ.items() if k != "USE_HUB_KERNELS"}
    if user_value is not None:
        env["USE_HUB_KERNELS"] = user_value

    result = subprocess.run(
        [
            sys.executable,
            "-c",
            "import os; import opendataloader_pdf.hybrid_server; "
            "print(os.environ['USE_HUB_KERNELS'])",
        ],
        env=env,
        capture_output=True,
        text=True,
        check=True,
    )

    assert result.stdout.strip() == expected
