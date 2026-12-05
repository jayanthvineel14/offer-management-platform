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
  NonNullableFormBuilder,
  ReactiveFormsModule,
  ValidationErrors,
  Validators,
} from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { debounceTime, filter, finalize } from 'rxjs';

import { Channel, Offer, OfferSummary, Product, RuleType } from '../../core/models';
import { OfferApi } from '../../core/offer-api';
import { applyProblemDetails, problemMessage } from '../../core/problem-details';
import { OfferDraftStore } from '../offer-draft.store';
import {
  CHANNELS,
  OfferFormValue,
  RULE_TYPES,
  RuleFormValue,
  addDays,
  defaultRuleValues,
  toOfferRequest,
} from '../offer-form';
import {
  dateRangeValidator,
  discountWithinCapValidator,
  overlapValidator,
} from '../offer-validators';

type RuleGroup = FormGroup<{
  type: FormControl<RuleType>;
  values: FormControl<string>;
}>;

const CODE_PATTERN = /^[A-Z0-9_]{2,40}$/;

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
  readonly saving = signal(false);
  readonly loading = signal(false);
  readonly formError = signal<string | null>(null);

  /** Set when editing an existing offer. */
  offerId: string | null = null;
  private version: number | null = null;

  readonly form = this.fb.group(
    {
      name: ['', [Validators.required, Validators.maxLength(120)]],
      productCode: ['', Validators.required],
      discountPercent: this.fb.control<number | null>(null, [
        Validators.required,
        Validators.min(0.01),
        Validators.max(100),
      ]),
      startDate: ['', Validators.required],
      endDate: ['', Validators.required],
      budgetCap: this.fb.control<number | null>(null, [Validators.required, Validators.min(1)]),
      eligibility: this.fb.array<RuleGroup>([]),
      audience: this.fb.group({
        segmentCode: ['', [Validators.required, Validators.pattern(CODE_PATTERN)]],
        channels: this.fb.control<Channel[]>(['EMAIL'], notEmptyArray),
        controlGroupPercent: [10, [Validators.required, Validators.min(0), Validators.max(50)]],
      }),
    },
    {
      validators: [dateRangeValidator, discountWithinCapValidator((code) => this.capFor(code))],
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

  /** Rows are tracked by their FormGroup instance, which is stable for the row's lifetime. */
  readonly trackRule = (_index: number, rule: RuleGroup): RuleGroup => rule;

  ngOnInit(): void {
    this.api
      .products()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (products) => {
          this.products.set(products);
          // Caps arrive after the form may already hold a discount.
          this.form.updateValueAndValidity();
        },
        error: (err: unknown) => this.formError.set(problemMessage(err)),
      });

    // Async validation finishes outside any template event, so tell OnPush to re-render.
    this.form.statusChanges
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.cdr.markForCheck());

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
      .subscribe(() => this.store.update(this.form.getRawValue()));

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
      ? [...control.value, channel].filter((c, i, all) => all.indexOf(c) === i)
      : control.value.filter((c) => c !== channel);
    control.markAsDirty();
    control.markAsTouched();
    control.setValue(next);
  }

  capFor(productCode: string): number | undefined {
    return this.products().find((p) => p.code === productCode)?.maxDiscountPercent;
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
    if (e['maxlength']) return `At most ${e['maxlength'].requiredLength} characters`;
    if (e['min']) return `Must be at least ${e['min'].min}`;
    if (e['max']) return `Must be at most ${e['max'].max}`;
    if (e['pattern']) return 'Use A-Z, 0-9 and _ (2 to 40 characters)';
    return 'Invalid value';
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
    const request = toOfferRequest(this.form.getRawValue());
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
    this.form.patchValue(value);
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
