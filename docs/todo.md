# TODO: Pydantic Feature Parity

## High Priority

- [x] Optional type - distinguish required vs optional fields
- [x] Default values - provide defaults when fields are missing
- [x] List/Vector type - validate collections like `[{:name :string}]`
- [x] Type coercion - auto-convert compatible types (e.g., `"30"` to `30`)

## Type System

- [x] Union type - `[:or :string :int]`
- [x] Literal type - `[:enum "a" "b" "c"]`
- [x] Enum support - `[:enum EnumVector]`
- [x] DateTime types - `:local-date`, `:local-time`, `:local-date-time`, `:offset-date-time`
- [x] Constrained string types - length, regex pattern (`[:string {:min 1}]`, `[:re #"..."]`)
- [ ] Constrained string types - email, URL
- [x] Constrained numeric types - min/max (`[:int {:min 0 :max 120}]`)
- [ ] Constrained numeric types - positive, negative shorthands
- [x] Set type - `[:set :int]`
- [x] Map with typed keys/values - `[:map-of :keyword :string]`

## Schema Features

- [ ] Field aliases
- [x] Custom validators (field-level) - `[:validate :int even? "must be even"]`
- [x] Model validators (cross-field validation) - `[:validate {:min :int :max :int} pred msg]`
- [ ] Computed fields
- [ ] Nested model references

## Model Features

- [ ] Model definition macro (BaseModel equivalent)
- [ ] Model inheritance
- [ ] JSON Schema generation
- [ ] Serialization customization
- [ ] Strict mode vs lax mode toggle

## Other

- [ ] Configuration options (extra keys handling, etc.)
- [ ] Generic models
- [ ] Discriminated unions
- [ ] Recursive model support
