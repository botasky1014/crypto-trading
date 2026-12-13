Test certificates for the mTLS tests of common-web (P9-T11), generated once with openssl and valid for 100 years:
`ca.crt` (the internal CA, its key was thrown away), `first.*` and `second.*` (two certificates it signed, CN and
DNS name `service-first` / `service-second`, server and client use), `foreign.*` (self-signed, another CA).
Test data only: none of these keys protects anything.
