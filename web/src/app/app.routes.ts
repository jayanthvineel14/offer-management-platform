import { Routes } from '@angular/router';

import { OfferBuilder } from './offers/offer-builder/offer-builder';
import { OfferDetail } from './offers/offer-detail/offer-detail';
import { OfferList } from './offers/offer-list';
import { DeliveryStatus } from './runs/delivery-status/delivery-status';
import { RunDetail } from './runs/run-detail/run-detail';
import { RunList } from './runs/run-list/run-list';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'offers' },
  { path: 'offers', component: OfferList, title: 'Offers' },
  { path: 'offers/new', component: OfferBuilder, title: 'New offer' },
  { path: 'offers/:id', component: OfferDetail, title: 'Offer' },
  { path: 'offers/:id/edit', component: OfferBuilder, title: 'Edit offer' },
  { path: 'runs', component: RunList, title: 'Decision runs' },
  { path: 'runs/:id', component: RunDetail, title: 'Decision run' },
  { path: 'runs/:id/delivery', component: DeliveryStatus, title: 'Delivery status' },
  { path: '**', redirectTo: 'offers' },
];
