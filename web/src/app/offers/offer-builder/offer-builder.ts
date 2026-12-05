import {
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  DestroyRef,
  OnInit,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  AbstractControl,
  FormArray,
  FormControl,
  FormGroup,
  FormRecord,
  NonNullableFormBuilder,
  ReactiveFormsModule,
  ValidationErrors,
  ValidatorFn,
  Validators,
} from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { debounceTime, filter, finalize } from 'rxjs';

import {
  Channel,
  ChannelLimit,
  Offer,
  OfferSummary,
  Product,
  RuleType,
  TermField,
  TermValue,
} from '../../core/models';
import { OfferApi } from '../../core/offer-api';
import { applyProblemDetails, problemMessage } from '../../core/problem-details';
import { OfferDraftStore } from '../offer-draft.store';
import {
  CHANNELS,
  MessageFormValue,
  OfferFormValue,
  RULE_TYPES,
  RuleFormValue,
  addDays,
  defaultRuleValues,
  emptyMessage,
  toOfferRequest,
} from '../offer-form';
import {
  TermProblem,
  containsText,
  dateRangeValidator,
  mentionsAll,
  overlapValidator,
  termConstraintsValidator,
  termValidators,
} from '../offer-validators';

type RuleGroup = FormGroup<{
  type: FormControl<RuleType>;
  values: FormControl<string>;
}>;

type MessageGroup = FormGroup<{
  subject: FormControl<string>;
  body: FormControl<string>;
}>;

type TermControl = FormControl<TermValue | null>;

const CODE_PATTERN = /^[A-Z0-9_]{2,40}$/;
const DISCLAIMER_VALIDATORS: ValidatorFn[] = [
  Validators.required,
  Validators.minLength(20),
  Validators.maxLength(1500),
];

function notEmptyArray(control: AbstractControl): ValidationErrors | null {
  const value = control.value as unknown[] | null;
  return value && value.length > 0 ? null : { required: true };
}

@Component({
  selector: 'app-offer-builder',
  imports: [ReactiveFormsModule, RouterLink],
  templateUrl: './offer-builder.html',
  styleUrl: './offer-builder.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class OfferBuilder implements OnInit {
  private readonly fb = inject(NonNullableFormBuilder);
  private readonly api = inject(OfferApi);
  private readonly store = inject(OfferDraftStore);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);
  private readonly cdr = inject(ChangeDetectorRef);

  readonly ruleTypes = RULE_TYPES;
  readonly channels = CHANNELS;
  readonly products = signal<Product[]>([]);
  readonly channelLimits = signal<ChannelLimit[]>([]);
  /** The product currently selected, whose schema drives the terms fields. */
  readonly product = signal<Product | null>(null);
  readonly saving = signal(false);
  readonly loading = signal(false);
  readonly formError = signal<string | null>(null);

  /** Set when editing an existing offer. */
  offerId: string | null = null;
  private version: number | null = null;
  /** Term and message values waiting for the product list or channel limits to arrive. */
  private termsSeed: Record<string, TermValue | null> | null = null;
  private messagesSeed: Partial<Record<Channel, MessageFormValue>> = {};

  readonly form = this.fb.group(
    {
      name: ['', [Validators.required, Validators.maxLength(120)]],
      productCode: ['', Validators.required],
      startDate: ['', Validators.required],
      endDate: ['', Validators.required],
      budgetCap: this.fb.control<number | null>(null, [Validators.required, Validators.min(1)]),
      terms: new FormRecord<TermControl>({}),
      disclaimer: ['', DISCLAIMER_VALIDATORS],
      messages: new FormRecord<MessageGroup>({}),
      eligibility: this.fb.array<RuleGroup>([]),
      audience: this.fb.group({
        segmentCode: ['ALL', [Validators.required, Validators.pattern(CODE_PATTERN)]],
        channels: this.fb.control<Channel[]>(['EMAIL'], notEmptyArray),
        controlGroupPercent: [10, [Validators.required, Validators.min(0), Validators.max(50)]],
        priority: [50, [Validators.required, Validators.min(0), Validators.max(100)]],
        valueScore: this.fb.control<number | null>(0, [Validators.required, Validators.min(0)]),
        audienceCap: this.fb.control<number | null>(100000, [
          Validators.required,
          Validators.min(1),
          Validators.max(5_000_000),
        ]),
      }),
    },
    {
      validators: [dateRangeValidator],
      asyncValidators: [
        overlapValidator((query) => this.api.checkOverlap(query), {
          excludeOfferId: () => this.offerId,
        }),
      ],
    },
  );

  get rules(): FormArray<RuleGroup> {
    return this.form.controls.eligibility;
  }

  get terms(): FormRecord<TermControl> {
    return this.form.controls.terms;
  }

  get messages(): FormRecord<MessageGroup> {
    return this.form.controls.messages;
  }

  /** Rows are tracked by their FormGroup instance, which is stable for the row's lifetime. */
  readonly trackRule = (_index: number, rule: RuleGroup): RuleGroup => rule;

  ngOnInit(): void {
    this.api
      .products()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (products) => {
          this.products.set(products);
          this.applyProduct(this.form.controls.productCode.value);
        },
        error: (err: unknown) => this.formError.set(problemMessage(err)),
      });
    this.api
      .channels()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (limits) => {
          this.channelLimits.set(limits);
          this.syncMessages();
        },
        error: (err: unknown) => this.formError.set(problemMessage(err)),
      });

    // Async validation finishes outside any template event, so tell OnPush to re-render.
    this.form.statusChanges
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.cdr.markForCheck());

    this.form.controls.productCode.valueChanges
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((code) => this.applyProduct(code));

    this.form.controls.audience.controls.channels.valueChanges
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.syncMessages());

    // A new start date suggests a 30 day campaign when no end date is set yet.
    // emitEvent: false keeps this programmatic change from re-triggering listeners.
    this.form.controls.startDate.valueChanges
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((start) => {
        const end = this.form.controls.endDate;
        if (start && !end.value) {
          end.setValue(addDays(start, 30), { emitEvent: false });
        }
      });

    // Only user edits go to the store; loading an offer into the form does not make it dirty.
    this.form.valueChanges
      .pipe(
        debounceTime(200),
        filter(() => this.form.dirty),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe(() => this.store.update(this.formValue()));

    const id = this.route.snapshot.paramMap.get('id');
    if (id) {
      this.loadOffer(id);
    } else {
      this.offerId = null;
      this.version = null;
      this.setFormValue(this.store.startNew().draft);
    }
  }

  addRule(type: RuleType = 'MIN_AGE'): void {
    this.rules.markAsDirty();
    this.rules.push(this.createRule({ type, values: defaultRuleValues(type) }));
  }

  removeRule(index: number): void {
    this.rules.markAsDirty();
    this.rules.removeAt(index);
  }

  hintFor(type: RuleType): string {
    return this.ruleTypes.find((t) => t.value === type)?.hint ?? '';
  }

  hasChannel(channel: Channel): boolean {
    return this.form.controls.audience.controls.channels.value.includes(channel);
  }

  toggleChannel(channel: Channel, checked: boolean): void {
    const control = this.form.controls.audience.controls.channels;
    const next = checked
      ? CHANNELS.filter((c) => c === channel || control.value.includes(c))
      : control.value.filter((c) => c !== channel);
    control.markAsDirty();
    control.markAsTouched();
    control.setValue(next);
  }

  /** Selected channels in display order. */
  selectedChannels(): Channel[] {
    return CHANNELS.filter((c) => this.hasChannel(c));
  }

  limitFor(channel: Channel): ChannelLimit | undefined {
    return this.channelLimits().find((l) => l.channel === channel);
  }

  /** Characters typed so far in a message field, for the counters next to it. */
  lengthOf(channel: Channel, part: 'subject' | 'body'): number {
    return this.messages.get(channel)?.get(part)?.value?.length ?? 0;
  }

  stepFor(field: TermField): string {
    return field.type === 'INTEGER' || field.scale === 0 ? '1' : (1 / 10 ** field.scale).toString();
  }

  /** First error message for a control, shown once the user has interacted with it. */
  errorFor(path: string): string | null {
    const control = this.form.get(path);
    if (!control || !control.errors || !(control.touched || control.dirty)) {
      return null;
    }
    const e = control.errors;
    if (e['server']) return String(e['server']);
    if (e['required']) return 'Required';
    if (e['minlength']) return `At least ${e['minlength'].requiredLength} characters`;
    if (e['maxlength']) return `At most ${e['maxlength'].requiredLength} characters`;
    if (e['min']) return `Must be at least ${e['min'].min}`;
    if (e['max']) return `Must be at most ${e['max'].max}`;
    if (e['scale']) {
      return e['scale'].max === 0 ? 'Must be a whole number' : `At most ${e['scale'].max} decimals`;
    }
    if (e['oneOf']) return `Choose one of ${(e['oneOf'].options as string[]).join(', ')}`;
    if (e['missingPhrases']) {
      return `Must mention ${(e['missingPhrases'] as string[]).map((p) => `"${p}"`).join(' and ')}`;
    }
    if (e['missingText']) return `Must include ${e['missingText']}`;
    if (e['pattern']) return 'Use A-Z, 0-9 and _ (2 to 40 characters)';
    return 'Invalid value';
  }

  /** A term's own error, or a rule between terms that this field breaks. */
  termError(name: string): string | null {
    const own = this.errorFor(`terms.${name}`);
    if (own) {
      return own;
    }
    const problems = (this.terms.errors?.['terms'] as TermProblem[] | undefined) ?? [];
    const problem = problems.find((p) => p.field === name);
    if (!problem || !(this.terms.touched || this.terms.dirty)) {
      return null;
    }
    const other = this.termLabel(problem.other).toLowerCase();
    return problem.kind === 'atLeast'
      ? `Must be at least the ${other}`
      : `Required when ${other} is set`;
  }

  get overlapConflicts(): OfferSummary[] {
    return (this.form.errors?.['overlap'] as OfferSummary[] | undefined) ?? [];
  }

  save(): void {
    if (this.form.pending) {
      this.formError.set('Still checking for overlapping offers; try again in a moment.');
      return;
    }
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.formError.set(null);
    this.saving.set(true);
    const request = toOfferRequest(this.formValue());
    const save$ = this.offerId
      ? this.api.update(this.offerId, request, this.version)
      : this.api.create(request);
    save$
      .pipe(
        finalize(() => this.saving.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (offer) => {
          this.store.markSaved(offer);
          void this.router.navigate(['/offers', offer.id]);
        },
        error: (err: unknown) => {
          const unmatched = applyProblemDetails(this.form, err);
          this.formError.set(unmatched.length > 0 ? unmatched.join('; ') : problemMessage(err));
          this.cdr.markForCheck();
        },
      });
  }

  private termLabel(name: string): string {
    return this.product()?.terms.find((t) => t.name === name)?.label ?? name;
  }

  private formValue(): OfferFormValue {
    return this.form.getRawValue() as OfferFormValue;
  }

  /**
   * Builds the terms controls from the product's schema. Values of terms the
   * old and new product share are kept, so switching between card tiers does
   * not wipe the limits already typed.
   */
  private applyProduct(code: string): void {
    const product = this.products().find((p) => p.code === code) ?? null;
    this.product.set(product);
    if (!product) {
      return;
    }
    const values = this.termsSeed ?? this.terms.getRawValue();
    this.termsSeed = null;
    for (const name of Object.keys(this.terms.controls)) {
      this.terms.removeControl(name, { emitEvent: false });
    }
    for (const field of product.terms) {
      const value = values[field.name] ?? (field.type === 'BOOLEAN' ? false : null);
      this.terms.addControl(field.name, new FormControl(value, termValidators(field)), {
        emitEvent: false,
      });
    }
    this.terms.setValidators(termConstraintsValidator(product.constraints));
    this.terms.updateValueAndValidity();
    const disclaimer = this.form.controls.disclaimer;
    disclaimer.setValidators([...DISCLAIMER_VALIDATORS, mentionsAll(product.disclaimerPhrases)]);
    disclaimer.updateValueAndValidity();
    this.cdr.markForCheck();
  }

  /** One message editor per selected channel, with that channel's limits. */
  private syncMessages(): void {
    const selected = this.form.controls.audience.controls.channels.value;
    for (const name of Object.keys(this.messages.controls) as Channel[]) {
      if (!selected.includes(name)) {
        this.messagesSeed[name] = this.messages.controls[name].getRawValue();
        this.messages.removeControl(name, { emitEvent: false });
      }
    }
    for (const channel of selected) {
      let group = this.messages.controls[channel];
      if (!group) {
        const seed = this.messagesSeed[channel] ?? emptyMessage();
        group = this.fb.group({ subject: seed.subject, body: seed.body });
        this.messages.addControl(channel, group, { emitEvent: false });
      }
      this.applyMessageLimits(channel, group);
    }
    this.messages.updateValueAndValidity();
    this.cdr.markForCheck();
  }

  private applyMessageLimits(channel: Channel, group: MessageGroup): void {
    const limit = this.limitFor(channel);
    const subject: ValidatorFn[] = [];
    const body: ValidatorFn[] = [Validators.required];
    if (limit) {
      if (limit.subjectMax > 0) {
        subject.push(Validators.required, Validators.maxLength(limit.subjectMax));
      }
      body.push(Validators.maxLength(limit.bodyMax));
      if (limit.requiredText) {
        body.push(containsText(limit.requiredText));
      }
    }
    group.controls.subject.setValidators(subject);
    group.controls.body.setValidators(body);
    group.controls.subject.updateValueAndValidity({ emitEvent: false });
    group.controls.body.updateValueAndValidity({ emitEvent: false });
  }

  private loadOffer(id: string): void {
    this.loading.set(true);
    this.api
      .get(id)
      .pipe(
        finalize(() => this.loading.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: (offer: Offer) => {
          this.offerId = offer.id;
          this.version = offer.version;
          this.store.startEditing(offer);
          this.setFormValue(this.store.snapshot.draft);
        },
        error: (err: unknown) => this.formError.set(problemMessage(err)),
      });
  }

  private setFormValue(value: OfferFormValue): void {
    this.rules.clear({ emitEvent: false });
    for (const rule of value.eligibility) {
      this.rules.push(this.createRule(rule), { emitEvent: false });
    }
    this.termsSeed = { ...value.terms };
    this.messagesSeed = { ...value.messages };
    for (const name of Object.keys(this.messages.controls)) {
      this.messages.removeControl(name, { emitEvent: false });
    }
    const { terms: _terms, messages: _messages, ...rest } = value;
    this.form.patchValue(rest);
    // patchValue fires productCode and channel changes, which rebuild terms and
    // messages from the seeds; this covers a product code that did not change.
    this.applyProduct(value.productCode);
    this.syncMessages();
    this.cdr.markForCheck();
  }

  private createRule(rule: RuleFormValue): RuleGroup {
    const group: RuleGroup = this.fb.group({
      type: this.fb.control<RuleType>(rule.type, Validators.required),
      values: this.fb.control(rule.values, Validators.required),
    });
    // Each rule type has its own value format, so switching type resets the
    // values without emitting a second change event.
    group.controls.type.valueChanges.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((type) => {
      group.controls.values.setValue(defaultRuleValues(type), { emitEvent: false });
    });
    return group;
  }
}
